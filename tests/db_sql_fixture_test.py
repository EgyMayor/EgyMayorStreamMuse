#!/usr/bin/env python3
"""Permanent host-SQLite fixture for Db page/pageAfter/count/cats SQL.

HONEST SCOPE: Db.java itself is NOT executed here. It extends
Android SQLiteOpenHelper and reads android.database.Cursor, so
it cannot run on the host without an emulator/Robolectric
(neither is in the logic-test path). What this fixture does:

  1. Asserts every SQL fragment below still appears verbatim
     in Db.java / MainActivity.java (buildQuery) /
     ScrollLogic.java (acctOrderCase). If the app SQL changes,
     this fails until the fixture is updated to match.
  2. Assembles the statements exactly the way Db assembles
     them (same where/order/arg order, replicated in the
     page()/page_after()/count() helpers below, each labelled
     with the Db branch it mirrors) and executes them against
     a real SQLite database (python3 sqlite3, in-memory).
  3. Walks pages/keysets and checks concatenation == the full
     ordered result, counts == page totals, no dup/missing
     rows across account boundaries, seq ties, dedupe, search,
     hidden-category and category-parent branches.

Not covered (Java-side, needs device/emulator): codeFor /
translateArgs account-code translation (fixture stores codes
directly, in user server order), Cursor->Item mapping,
acctFillable branch choice itself (replicated, not called),
Writer/staging/migrations, CancellationSignal.

Run: python3 tests/db_sql_fixture_test.py  (exit 1 on failure)
Wired into build.sh, .github/workflows/logic-test.yml and
./gradlew test.
"""
import pathlib
import sqlite3
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "src/com/egymayor/muse"

passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
    else:
        failed += 1
        print(f"FAIL: {name} {detail}")


# ------------------------------------------------------------------
# 1. Exact SQL fragments, asserted verbatim in the app sources.
# ------------------------------------------------------------------
FRAGMENTS = {
    "Db.java": [
        "CREATE TABLE items(acctId TEXT NOT NULL,kind INT NOT NULL,",
        "id TEXT,name TEXT,img TEXT,cat TEXT,ext TEXT,url TEXT,",
        "archive INT,rating INT,nameNorm TEXT,seq INT NOT NULL,",
        "PRIMARY KEY(acctId,kind,seq,id)) WITHOUT ROWID",
        "CREATE TABLE cats(acctId TEXT,kind INT,id TEXT,name TEXT,"
        "count INT,seq INT,parent TEXT)",
        "CREATE INDEX IF NOT EXISTS idx_items_key",
        "ON items(acctId,kind,id)",
        "CREATE INDEX IF NOT EXISTS idx_cats ON cats(acctId,kind,seq)",
        "SELECT acctId,id,name,count,parent FROM cats",
        "WHERE acctId=? AND kind=?",
        "ORDER BY seq",
        "SELECT COUNT(*) FROM items WHERE ",
        "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating,seq"
        " FROM items WHERE ",
        "AND acctId=?",
        "AND (seq > ? OR (seq = ? AND id > ?))",
        "ORDER BY seq,id LIMIT ?",
        "LIMIT ? OFFSET ?",
        "offset <= 2000",
        " > CAST(? AS INTEGER) OR (",
        "= CAST(? AS INTEGER)",
        "AND (seq > ? OR (seq = ? AND id > ?))))",
        ",seq,id LIMIT ?",
        "SELECT acctId,COUNT(*) FROM items WHERE acctId IN (",
        ") AND kind=? GROUP BY acctId",
        "SELECT acctId,kind,COUNT(*) FROM items",
        "GROUP BY acctId,kind",
        "WHERE acctId=? AND kind=? AND id=? LIMIT 1",
        '"@ACCT@,seq".equals(q.order)',
        "!hasSelect(q.where)",
        "hasTopLevelAcctClause(q.where)",
        '") AND acctId=?"',
        '") AND (seq > ? OR (seq = ? AND id > ?))"',
        '") AND (" + acctCase',
        '" > CAST(? AS INTEGER) OR ("',
        "escapeLikeArg",
    ],
    "MainActivity.java": [
        '"acctId IN (" + Db.marks(ids.size()) + ")"',
        "AND kind=?",
        "AND coalesce(nullif(nameNorm,''),name) LIKE ?",
        "AND acctId=? AND cat IN (",
        "AND NOT (acctId=? AND cat=?)",
        ") AND (acctId,kind,seq) IN",
        "(SELECT acctId,kind,MIN(seq) FROM items",
        "GROUP BY CASE WHEN name IS NULL",
        "OR name='' THEN 'row:' || acctId || kind",
        "|| seq || id ELSE coalesce(",
        "nullif(nameNorm,''),lower(name)) END)",
        "coalesce(nullif(nameNorm,''),lower(name)),@ACCT@,seq",
        "coalesce(nullif(nameNorm,''),lower(name)) DESC,@ACCT@,seq",
        "seq DESC,@ACCT@",
    ],
    "ScrollLogic.java": [
        "CASE acctId",
        "WHEN ? THEN ",
        "ELSE ",
        '"0+0"',
    ],
}


def check_fragments():
    for fname, frags in FRAGMENTS.items():
        text = (SRC / fname).read_text(encoding="utf-8")
        for frag in frags:
            check(f"fragment in {fname}: {frag[:52]}", frag in text)


# ------------------------------------------------------------------
# 2. Replicated assembly (mirrors Db / MainActivity.buildQuery).
#    acct ids here are the stored short codes; user server
#    order is deliberately non-lexical: 2, 10, 1.
# ------------------------------------------------------------------
USER_ORDER = ["2", "10", "1"]
ITEM_COLS = ("acctId,kind,id,name,img,cat,ext,url,archive,"
             "rating,seq")


def marks(n):
    return ",".join("?" * n)  # Db.marks


def acct_order_case(count):
    # ScrollLogic.acctOrderCase
    if count <= 1:
        return "0+0"
    return ("CASE acctId" + "".join(f" WHEN ? THEN {i}"
                                    for i in range(count))
            + f" ELSE {count} END")


class Query:
    def __init__(self, where, args, order="@ACCT@,seq",
                 acct_order=None):
        self.where, self.args, self.order = where, args, order
        self.acct_order = acct_order or []


def build_query(ids, kind, search_tokens=(), cat=None,
                hidden=(), dedupe=False, order="@ACCT@,seq"):
    """Mirror MainActivity.buildQuery branches."""
    if not ids:
        return Query("0", [])
    w = f"acctId IN ({marks(len(ids))})"
    args = list(ids)
    w += " AND kind=?"
    args.append(str(kind))
    if search_tokens:
        for tok in sorted(search_tokens, key=len, reverse=True):
            w += " AND coalesce(nullif(nameNorm,''),name) LIKE ?"
            args.append(f"%{tok}%")
        for acct, cat_id in hidden:
            w += " AND NOT (acctId=? AND cat=?)"
            args += [acct, cat_id]
    elif cat is not None:
        acct, cat_ids = cat
        w += f" AND acctId=? AND cat IN ({marks(len(cat_ids))})"
        args.append(acct)
        args += cat_ids
        for h_acct, h_cat in hidden:
            if (h_acct, h_cat) == (acct, cat_ids[0]):
                continue  # exceptCatId: the opened category
            w += " AND NOT (acctId=? AND cat=?)"
            args += [h_acct, h_cat]
    else:
        for acct, cat_id in hidden:
            w += " AND NOT (acctId=? AND cat=?)"
            args += [acct, cat_id]
    if dedupe:
        base, dup_args = w, list(args)
        w = (f"({base}) AND (acctId,kind,seq) IN"
             f" (SELECT acctId,kind,MIN(seq) FROM items"
             f" WHERE ({base})"
             " GROUP BY CASE WHEN name IS NULL"
             " OR name='' THEN 'row:' || acctId || kind"
             " || seq || id ELSE coalesce("
             "nullif(nameNorm,''),lower(name)) END)")
        args += dup_args
    return Query(w, args, order, list(ids))


def acct_fillable(q):
    # Db.acctFillable is structural (hasSelect +
    # hasTopLevelAcctClause); for the builder shapes above
    # it reduces to this. Dedupe (SELECT subquery) excluded.
    return (q.order == "@ACCT@,seq" and len(q.acct_order) > 1
            and q.where.startswith("acctId IN (")
            and "SELECT" not in q.where)


def page_acct_fill(db, q, offset, limit, last=None):
    # Db.pageAcctFill, replicated (skip across servers)
    out, skip = [], max(0, offset)
    start = 0 if last is None else q.acct_order.index(last[0])
    for i in range(start, len(q.acct_order)):
        if len(out) >= limit:
            break
        args = list(q.args)
        where = "(" + q.where + ") AND acctId=?"
        args.append(q.acct_order[i])
        if last is not None and i == start:
            where += " AND (seq > ? OR (seq = ? AND id > ?))"
            args += [str(last[1]), str(last[1]), last[2]]
        want = limit - len(out) + skip
        args.append(str(want))
        sql = (f"SELECT {ITEM_COLS} FROM items WHERE {where}"
               " ORDER BY seq,id LIMIT ?")
        for row in db.execute(sql, args):
            if skip > 0:
                skip -= 1
                continue
            out.append(row)
            if len(out) >= limit:
                break
    return out


def page(db, q, offset, limit):
    # Db.page, replicated
    if acct_fillable(q) and offset <= 2000:
        return page_acct_fill(db, q, offset, limit)
    args, order = list(q.args), q.order
    if "@ACCT@" in order:
        n = len(q.acct_order)
        if n <= 1:
            order = (order.replace("@ACCT@,seq", "seq,id")
                     .replace(",@ACCT@", "")
                     .replace("@ACCT@", "seq"))
        else:
            order = order.replace("@ACCT@", acct_order_case(n))
            args += q.acct_order
    args += [str(limit), str(offset)]
    sql = (f"SELECT {ITEM_COLS} FROM items WHERE {q.where}"
           f" ORDER BY {order} LIMIT ? OFFSET ?")
    return db.execute(sql, args).fetchall()


def page_after(db, q, last, limit):
    # Db.pageAfter, replicated. last = (acctId, seq, id)
    if last is None or last[1] < 0 or q.order != "@ACCT@,seq":
        return None
    n = len(q.acct_order)
    if n <= 1:
        args = list(q.args) + [str(last[1]), str(last[1]),
                               last[2], str(limit)]
        sql = (f"SELECT {ITEM_COLS} FROM items WHERE ({q.where})"
               " AND (seq > ? OR (seq = ? AND id > ?))"
               " ORDER BY seq,id LIMIT ?")
        return db.execute(sql, args).fetchall()
    if acct_fillable(q):
        return page_acct_fill(db, q, 0, limit, last)
    args = list(q.args)
    case = acct_order_case(n)
    last_pos = q.acct_order.index(last[0])
    where = ("(" + q.where + f") AND ({case} > CAST(? AS INTEGER) OR ("
             f"{case} = CAST(? AS INTEGER) AND (seq > ? OR (seq = ? AND id > ?))))")
    args += q.acct_order
    args.append(str(last_pos))
    args += q.acct_order
    args += [str(last_pos), str(last[1]), str(last[1]), last[2]]
    args += q.acct_order
    args.append(str(limit))
    sql = (f"SELECT {ITEM_COLS} FROM items WHERE {where}"
           f" ORDER BY {case},seq,id LIMIT ?")
    return db.execute(sql, args).fetchall()


def count(db, q):
    # Db.count, replicated
    return db.execute(
        f"SELECT COUNT(*) FROM items WHERE {q.where}",
        q.args).fetchone()[0]


def cats(db, acct_ids, kind):
    # Db.cats SQL + its id/parent transform, replicated
    out = []
    for acct in acct_ids:
        for row in db.execute(
                "SELECT acctId,id,name,count,parent FROM cats"
                " WHERE acctId=? AND kind=? ORDER BY seq",
                [acct, str(kind)]):
            real, cid, name, cnt, parent = row
            # Db transform verbatim: only null/"0" mean no
            # parent; a stored "" becomes "acct|" (never
            # equals a real cat id, so parent matching in
            # MainActivity is unaffected, but it is not "").
            out.append((f"{real}|{cid}", name, cnt,
                        "" if parent is None or parent == "0"
                        else f"{real}|{parent}"))
    return out


# ------------------------------------------------------------------
# 3. Fixture data + assertions.
# ------------------------------------------------------------------
# (acct, kind, id, name, cat, nameNorm, seq)
ITEMS = [
    ("2", 1, "a1", "Alpha", "c1", "", 0),
    ("2", 1, "a2", "beta", "c2", "", 1),
    ("2", 1, "a3", "Alpha", "c1", "", 2),      # dedupe dup title
    ("2", 1, "a4", "", "c2", "", 3),           # empty names
    ("2", 1, "a5", "", "c2", "", 4),           # never collapse
    ("2", 1, "a6", "مسلسل الليل", "c1", "مسلسل الليل", 5),
    ("2", 1, "a7", "Zeta", "c1a", "", 6),      # sub-category
    ("10", 1, "b1", "Alpha", "c9", "", 0),
    ("10", 1, "b2", "Gamma", "c9", "", 1),
    ("10", 1, "b2x", "Gamma Two", "c9", "", 1),  # seq tie
    ("10", 1, "b3", "delta", "c9", "", 2),
    ("1", 1, "d1", "Alpha", "c1", "", 0),
    ("1", 1, "d2", "Epsilon", "c3", "", 1),    # hidden cat
    ("2", 0, "L1", "Channel One", "lc1", "", 0),
    ("10", 0, "L2", "Channel Two", "lc1", "", 0),
    ("2", 2, "s1", "Series One", "sc1", "", 0),
]
CATS = [
    ("2", 1, "c1", "Movies A", 4, 0, "0"),
    ("2", 1, "c1a", "Sub A", 1, 1, "c1"),
    ("2", 1, "c2", "Movies B", 3, 2, ""),
    ("10", 1, "c9", "Movies C", 4, 0, None),
    ("1", 1, "c1", "Movies D", 1, 0, "0"),
    ("1", 1, "c3", "Hidden", 1, 1, "0"),
    ("2", 0, "lc1", "Live", 1, 0, "0"),
]
BULK = 2100  # kind 0 on acct 2, seq 100.. : deep-offset path


def keys(rows):
    return [(r[0], r[2]) for r in rows]  # (acctId, id)


def expected_default(kind, ids=USER_ORDER):
    rows = [it for it in ITEMS if it[1] == kind and it[0] in ids]
    rows.sort(key=lambda it: (ids.index(it[0]), it[6], it[2]))
    return [(it[0], it[2]) for it in rows]


def walk_pages(db, q, size):
    out, offset = [], 0
    while True:
        rows = page(db, q, offset, size)
        if not rows:
            return out
        out += keys(rows)
        offset += len(rows)


def walk_after(db, q, size):
    out, last = [], None
    while True:
        if last is None:
            rows = page(db, q, 0, size)
        else:
            rows = page_after(db, q, last, size)
            if rows is None:
                return out, False
        if not rows:
            return out, True
        out += keys(rows)
        r = rows[-1]
        last = (r[0], r[10], r[2])  # acctId, seq, id


def main():
    check_fragments()
    db = sqlite3.connect(":memory:")
    # Schema exactly as Db.onCreate + createIndexes assemble it.
    db.execute(
        "CREATE TABLE items(acctId TEXT NOT NULL,kind INT NOT NULL,"
        "id TEXT,name TEXT,img TEXT,cat TEXT,ext TEXT,url TEXT,"
        "archive INT,rating INT,nameNorm TEXT,seq INT NOT NULL,"
        "PRIMARY KEY(acctId,kind,seq,id)) WITHOUT ROWID")
    db.execute(
        "CREATE TABLE cats(acctId TEXT,kind INT,id TEXT,name TEXT,"
        "count INT,seq INT,parent TEXT)")
    db.execute("CREATE INDEX IF NOT EXISTS idx_items_key"
               " ON items(acctId,kind,id)")
    db.execute("CREATE INDEX IF NOT EXISTS idx_cats"
               " ON cats(acctId,kind,seq)")
    db.executemany(
        "INSERT INTO items(acctId,kind,id,name,img,cat,ext,url,"
        "archive,rating,nameNorm,seq) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        [(a, k, i, n, "", c, "", "", 0, 0, norm, seq)
         for a, k, i, n, c, norm, seq in ITEMS])
    db.executemany(
        "INSERT INTO items(acctId,kind,id,name,img,cat,ext,url,"
        "archive,rating,nameNorm,seq) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        [("2", 0, f"bulk{seq}", f"Bulk {seq}", "", "lc1", "", "",
          0, 0, "", 100 + seq) for seq in range(BULK)])
    db.executemany("INSERT INTO cats VALUES (?,?,?,?,?,?,?)", CATS)

    # cats: user server order, provider seq, parent transform
    got = cats(db, USER_ORDER, 1)
    check("cats order + parent transform",
          got == [("2|c1", "Movies A", 4, ""),
                  ("2|c1a", "Sub A", 1, "2|c1"),
                  ("2|c2", "Movies B", 3, "2|"),
                  ("10|c9", "Movies C", 4, ""),
                  ("1|c1", "Movies D", 1, ""),
                  ("1|c3", "Hidden", 1, "")], str(got))
    check("cats kind filter", len(cats(db, USER_ORDER, 0)) == 1)

    # count + page, default order, multi-account acctFill
    q = build_query(USER_ORDER, 1)
    exp = expected_default(1)
    check("count all movies", count(db, q) == len(exp) == 13)
    check("page walk size 4 == full ordered list",
          walk_pages(db, q, 4) == exp)
    check("page offset slice across account boundary",
          keys(page(db, q, 6, 4)) == exp[6:10])
    check("page past end empty", page(db, q, 100, 4) == [])
    walked, ok = walk_after(db, q, 4)
    check("pageAfter acctFill walk == full list, no dup/missing",
          ok and walked == exp, str(walked))

    # single account: seq,id order + keyset with seq tie
    q1 = build_query(["10"], 1)
    exp1 = expected_default(1, ["10"])
    check("single-account page + count",
          keys(page(db, q1, 0, 10)) == exp1
          and count(db, q1) == 4)
    walked, ok = walk_after(db, q1, 2)  # b2/b2x share seq 1
    check("single-account pageAfter seq tie", ok and walked == exp1,
          str(walked))

    # search branches (LIKE on coalesce(nameNorm,name))
    qs = build_query(USER_ORDER, 1, search_tokens=["alpha"])
    check("search alpha count+page (case-insensitive)",
          count(db, qs) == 4
          and keys(page(db, qs, 0, 10))
          == [("2", "a1"), ("2", "a3"), ("10", "b1"), ("1", "d1")])
    walked, ok = walk_after(db, qs, 3)
    check("search pageAfter acctFill", ok and len(walked) == 4)
    qa = build_query(USER_ORDER, 1, search_tokens=["مسلسل"])
    check("search Arabic via nameNorm",
          keys(page(db, qa, 0, 10)) == [("2", "a6")])
    qm = build_query(USER_ORDER, 1,
                     search_tokens=["gamma", "two"])
    check("search multi-token AND",
          keys(page(db, qm, 0, 10)) == [("10", "b2x")])
    qh = build_query(USER_ORDER, 1, search_tokens=["epsilon"],
                     hidden=[("1", "c3")])
    check("search still excludes hidden cats", count(db, qh) == 0)

    # category branch: parent includes sub, hidden sub excluded
    qc = build_query(USER_ORDER, 1, cat=("2", ["c1", "c1a"]))
    check("category parent+sub page+count",
          keys(page(db, qc, 0, 10))
          == [("2", "a1"), ("2", "a3"), ("2", "a6"), ("2", "a7")]
          and count(db, qc) == 4)
    qch = build_query(USER_ORDER, 1, cat=("2", ["c1", "c1a"]),
                      hidden=[("2", "c1a")])
    check("category hidden sub excluded, opened cat kept",
          keys(page(db, qch, 0, 10))
          == [("2", "a1"), ("2", "a3"), ("2", "a6")])

    # hidden exclusion in All branch
    qall = build_query(USER_ORDER, 1, hidden=[("1", "c3")])
    check("All excludes hidden, count matches",
          count(db, qall) == 12
          and ("1", "d2") not in keys(page(db, qall, 0, 50)))

    # dedupe: GROUP BY title is GLOBAL across accounts (the
    # group key has no acctId except for empty names), so
    # "Alpha" on three servers collapses to ONE survivor --
    # and which account survives is SQLite's bare-column
    # choice for MIN(seq), not user server order. Assert
    # the invariant, not the arbitrary survivor.
    qd = build_query(USER_ORDER, 1, dedupe=True)
    check("dedupe not acctFillable (SELECT subquery)",
          not acct_fillable(qd))
    deduped = keys(page(db, qd, 0, 50))
    alphas = [k for k in deduped
              if k in (("2", "a1"), ("2", "a3"),
                       ("10", "b1"), ("1", "d1"))]
    check("dedupe count: one global Alpha, empties kept",
          count(db, qd) == len(deduped) == 10
          and len(alphas) == 1
          and ("2", "a4") in deduped and ("2", "a5") in deduped,
          str(deduped))
    check("dedupe page walk == deduped list",
          walk_pages(db, qd, 5) == deduped)
    # Dedupe multi-account pageAfter: integer CASE position
    # must CAST the text-bound lastPos arg (SQLite integer <
    # text made CASE > '0' always false; deep scroll stopped
    # after page 1). Full keyset walk == deduped list.
    walked, ok = walk_after(db, qd, 3)
    check("dedupe pageAfter walk == deduped list",
          ok and walked == deduped, str(walked))
    check("mechanism: int CASE vs text arg needs CAST",
          db.execute("SELECT (CASE '2' WHEN '2' THEN 0 END)"
                     " > '0', (CASE '2' WHEN '2' THEN 0 END)"
                     " = '0', (CASE '2' WHEN '2' THEN 0 END)"
                     " = CAST('0' AS INTEGER)").fetchone()
          == (0, 0, 1))

    # prepare() LIKE escaping, replicated for the search
    # shape: token "a%" must match literally (nothing),
    # not as a wildcard (which would match Alpha etc).
    qw = build_query(USER_ORDER, 1, search_tokens=["a%"])
    qw.where = qw.where.replace("LIKE ?", "LIKE ? ESCAPE '\\'")
    qw.args = [a.replace("%a%%", "%a\\%%") for a in qw.args]
    check("search LIKE ESCAPE: % in token is literal",
          count(db, qw) == 0, str(qw.args))

    # sort orders (CASE path, args after where args)
    qaz = build_query(USER_ORDER, 1,
                      order="coalesce(nullif(nameNorm,''),"
                            "lower(name)),@ACCT@,seq")
    az = keys(page(db, qaz, 0, 50))
    check("A-Z page: empties first, alpha group in server order",
          az[:2] == [("2", "a4"), ("2", "a5")]
          and az[2:6] == [("2", "a1"), ("2", "a3"),
                          ("10", "b1"), ("1", "d1")]
          and len(az) == 13, str(az))
    qza = build_query(USER_ORDER, 1,
                      order="coalesce(nullif(nameNorm,''),"
                            "lower(name)) DESC,@ACCT@,seq")
    za = keys(page(db, qza, 0, 50))
    check("Z-A page: Arabic norm first (codepoint), then Zeta",
          za[:2] == [("2", "a6"), ("2", "a7")]
          and za[-2:] == [("2", "a4"), ("2", "a5")]
          and len(za) == 13, str(za))
    qnew = build_query(USER_ORDER, 1, order="seq DESC,@ACCT@")
    newest = keys(page(db, qnew, 0, 3))
    check("Newest page: highest seq first",
          newest[0] == ("2", "a7"), str(newest))

    # empty scope + counts SQL
    check("empty ids where=0", count(db, build_query([], 1)) == 0)
    rows = db.execute(
        "SELECT acctId,COUNT(*) FROM items WHERE acctId IN (?,?,?)"
        " AND kind=? GROUP BY acctId",
        USER_ORDER + ["1"]).fetchall()
    check("countsByAccount GROUP BY",
          dict(rows) == {"2": 7, "10": 4, "1": 2}, str(rows))
    rows = db.execute(
        "SELECT acctId,kind,COUNT(*) FROM items"
        " WHERE acctId IN (?,?,?) GROUP BY acctId,kind",
        USER_ORDER).fetchall()
    totals = {}
    for _acct, kind, n in rows:
        if 0 <= kind < 3:
            totals[kind] = totals.get(kind, 0) + n
    check("totals GROUP BY acctId,kind",
          totals == {0: BULK + 2, 1: 13, 2: 1}, str(totals))

    # byKey
    row = db.execute(
        f"SELECT {ITEM_COLS} FROM items"
        " WHERE acctId=? AND kind=? AND id=? LIMIT 1",
        ["10", "1", "b2x"]).fetchone()
    check("byKey finds seq-tie row", row is not None
          and row[3] == "Gamma Two")

    # deep offset: acctFillable but offset>2000 -> CASE path;
    # pageAfter deep keyset on the same bulk kind
    qb = build_query(USER_ORDER, 0)
    check("bulk count", count(db, qb) == BULK + 2)
    deep = page(db, qb, 2001, 5)
    check("deep offset CASE page slice",
          [r[2] for r in deep]
          == [f"bulk{2000 + i}" for i in range(5)],
          str([r[2] for r in deep]))
    after = page_after(db, qb, ("2", 100 + 2095, "bulk2095"), 10)
    check("pageAfter crossing into next account at bulk end",
          keys(after) == [("2", f"bulk{2096 + i}")
                          for i in range(4)] + [("10", "L2")],
          str(keys(after)))

    # planner: per-server fill query seeks, does not scan all
    plan = " ".join(str(r) for r in db.execute(
        "EXPLAIN QUERY PLAN SELECT " + ITEM_COLS +
        " FROM items WHERE acctId IN (?,?,?) AND kind=?"
        " AND acctId=? ORDER BY seq,id LIMIT ?",
        USER_ORDER + ["0", "2", "200"]))
    check("acctFill plan uses SEARCH (PK), no full SCAN",
          "SEARCH" in plan and "SCAN items" not in plan, plan)

    print(f"\n{passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
