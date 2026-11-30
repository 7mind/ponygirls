#!/usr/bin/env python3
"""Question: do ClickHouse's experimental transactions (BEGIN TRANSACTION / COMMIT) give an atomic change of two tables
over HTTP in this version, what do they need, what do they cost and what do they not give?

The server gets an embedded Keeper and allow_experimental_transactions. Steps: (A) who sees two INSERTs of an open transaction: a session outside any
transaction and a session in a transaction of its own; (B) SIGKILL before COMMIT leaves neither; (C) ROUNDS transactions with a
SIGKILL at a random moment: after the restart both tables hold the same rows; (D) latency of BEGIN + 2 INSERT + COMMIT;
(E) two transactions that insert the same key both commit (no uniqueness, no write conflict between INSERTs);
(F) what the server answers to a lightweight UPDATE and DELETE inside a transaction.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/09_transactions.py
"""
import random, statistics, threading, time, uuid
import chlab

CONFIG = chlab.KEEPER

r = chlab.Report("09 experimental transactions")
with chlab.server("txn", config=CONFIG) as s:
    r.note("server", s.version())
    r.note("tier of the transaction settings", s.rows("SELECT name, tier FROM system.settings WHERE name IN ('implicit_transaction','throw_on_unsupported_query_inside_transaction')"))
    s.multi("CREATE TABLE a(k UInt64, v String) ENGINE=MergeTree ORDER BY k; CREATE TABLE b(k UInt64, v String) ENGINE=MergeTree ORDER BY k")
    counts = lambda: [int(s.one("SELECT count() FROM a")), int(s.one("SELECT count() FROM b"))]
    def txn(k, commit=True, sid=None):
        sid = sid or uuid.uuid4().hex
        s.q("BEGIN TRANSACTION", session_id=sid)
        s.q(f"INSERT INTO a VALUES ({k},'a')", session_id=sid, async_insert=0)
        s.q(f"INSERT INTO b VALUES ({k},'b')", session_id=sid, async_insert=0)
        if commit:
            s.q("COMMIT", session_id=sid)
        return sid

    sid = txn(1, commit=False)
    # First hypothesis, refuted on 2026-11-30: a session without a transaction of its own sees nothing before COMMIT.
    r.check("A: rows [a, b] seen before COMMIT by another session that is NOT in a transaction (it reads uncommitted rows)", [1, 1], counts())
    other = uuid.uuid4().hex; s.q("BEGIN TRANSACTION", session_id=other)
    r.check("A: rows [a, b] seen before COMMIT by another session inside its own transaction", [0, 0], [int(s.one("SELECT count() FROM a", session_id=other)), int(s.one("SELECT count() FROM b", session_id=other))])
    s.q("COMMIT", session_id=other)
    r.check("A: rows [a, b] seen inside the transaction", [1, 1], [int(s.one("SELECT count() FROM a", session_id=sid)), int(s.one("SELECT count() FROM b", session_id=sid))])
    s.q("COMMIT", session_id=sid)
    r.check("A: rows [a, b] after COMMIT", [1, 1], counts())

    txn(2, commit=False)
    s.kill9(); s.restart_after_kill()
    r.check("B: rows [a, b] after SIGKILL before COMMIT (one committed transaction, one open)", [1, 1], counts())

    acknowledged, k, kills = 0, 100, 0
    for round_ in range(4):
        stop = threading.Event()
        def killer():
            time.sleep(random.uniform(0.3, 1.5)); stop.set(); s.kill9()
        th = threading.Thread(target=killer); th.start()
        try:
            while not stop.is_set():
                k += 1; txn(k); acknowledged += 1
        except Exception:  # noqa: BLE001 - the server was killed under the transaction
            pass
        th.join(); s.restart_after_kill(); kills += 1
        ca, cb = counts()
        r.check(f"C: round {round_ + 1}: a and b hold the same keys after SIGKILL", 0, int(s.one("SELECT count() FROM (SELECT k FROM a) x FULL JOIN (SELECT k FROM b) y USING k WHERE x.k=0 OR y.k=0 SETTINGS join_use_nulls=0")))
        r.check(f"C: round {round_ + 1}: every acknowledged COMMIT is there (rows of a at least 1 + acknowledged)", True, ca >= 1 + acknowledged)
    r.note("C: transactions acknowledged over the rounds, rows in a", (acknowledged, counts()[0]))

    lat = []
    for i in range(300):
        t0 = time.perf_counter(); txn(10_000 + i); lat.append((time.perf_counter() - t0) * 1000)
    r.note("D: BEGIN + 2 INSERT + COMMIT, four HTTP requests, ms p50/p99", "%.1f / %.1f" % (statistics.median(lat), sorted(lat)[int(len(lat) * .99)]))
    lat = []
    for i in range(300):
        t0 = time.perf_counter()
        s.q(f"INSERT INTO a VALUES ({20_000 + i},'a')", async_insert=0); s.q(f"INSERT INTO b VALUES ({20_000 + i},'b')", async_insert=0)
        lat.append((time.perf_counter() - t0) * 1000)
    r.note("D: the same two INSERTs without a transaction, two HTTP requests, ms p50/p99", "%.1f / %.1f" % (statistics.median(lat), sorted(lat)[int(len(lat) * .99)]))

    s1, s2 = uuid.uuid4().hex, uuid.uuid4().hex
    for sid in (s1, s2):
        s.q("BEGIN TRANSACTION", session_id=sid); s.q("INSERT INTO a VALUES (777777,'dup')", session_id=sid, async_insert=0)
    for sid in (s1, s2):
        s.q("COMMIT", session_id=sid)
    r.check("E: rows with the key that two concurrent transactions inserted", 2, int(s.one("SELECT count() FROM a WHERE k=777777")))

    for name, sql in (("lightweight UPDATE", "UPDATE a SET v='u' WHERE k=1"), ("lightweight DELETE", "DELETE FROM a WHERE k=1"), ("ALTER UPDATE", "ALTER TABLE a UPDATE v='u' WHERE k=1")):
        sid = uuid.uuid4().hex; s.q("BEGIN TRANSACTION", session_id=sid)
        try:
            s.q(sql, session_id=sid); out = "accepted"
        except chlab.HttpError as e:
            out = f"HTTP {e.status} code {e.headers.get('X-ClickHouse-Exception-Code')}: {e.body[:160]}"
        try:
            s.q("ROLLBACK", session_id=sid)
        except chlab.HttpError:
            pass
        r.note(f"F: {name} inside a transaction", out)
r.done()
