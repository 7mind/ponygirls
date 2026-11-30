#!/usr/bin/env python3
"""Question: can an INSERT whose outcome is unknown be sent again without writing its rows twice, on a non-replicated
MergeTree table?

Steps: (A) the default (no deduplication window): a repeated block is written twice; (B) with a window and a token: the
repeat writes nothing, whatever its rows; (C) the window survives SIGKILL; (D) the window is finite: a repeat after
more inserts than the window is written again; (E) blocks with equal rows and no token are also dropped (a hazard);
(F) a repeat after SIGKILL between the source part and a materialized view's target fills the target.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/02_idempotent_retry.py
"""
import json, threading, time
import chlab

SYNC = dict(async_insert=0)
r = chlab.Report("02 idempotent retry")
with chlab.server("retry") as s:
    r.note("server", s.version())
    r.note("defaults", s.rows("SELECT name,value FROM system.merge_tree_settings WHERE name='non_replicated_deduplication_window' UNION ALL SELECT name,value FROM system.settings WHERE name IN ('insert_deduplicate','deduplicate_blocks_in_dependent_materialized_views')"))
    count = lambda t: int(s.one(f"SELECT count() FROM {t}"))

    s.q("CREATE TABLE plain(k UInt64, v String) ENGINE=MergeTree ORDER BY k")
    for _ in range(2):
        s.q("INSERT INTO plain VALUES (1,'a')", insert_deduplication_token="t1", **SYNC)
    r.check("A: default table, the same block and token twice: rows", 2, count("plain"))

    s.q("CREATE TABLE d(k UInt64, v String) ENGINE=MergeTree ORDER BY k SETTINGS non_replicated_deduplication_window=3")
    st, h1, _ = s.request("INSERT INTO d VALUES (1,'a')", insert_deduplication_token="t1", **SYNC)
    st, h2, _ = s.request("INSERT INTO d VALUES (1,'a')", insert_deduplication_token="t1", **SYNC)
    r.check("B: window 3, the same block and token twice: rows", 1, count("d"))
    r.note("B: X-ClickHouse-Summary of the first and of the repeated INSERT", (json.loads(h1["X-ClickHouse-Summary"])["written_rows"], json.loads(h2["X-ClickHouse-Summary"])["written_rows"]))
    s.q("INSERT INTO d VALUES (99,'other rows, same token')", insert_deduplication_token="t1", **SYNC)
    r.check("B: other rows under the same token are dropped too (the token alone identifies the block)", 1, count("d"))

    s.kill9(); s.restart_after_kill()
    s.q("INSERT INTO d VALUES (1,'a')", insert_deduplication_token="t1", **SYNC)
    r.check("C: the repeat after SIGKILL and restart is still dropped", 1, count("d"))

    for i in range(2, 6):
        s.q(f"INSERT INTO d VALUES ({i},'x')", insert_deduplication_token=f"t{i}", **SYNC)
    s.q("INSERT INTO d VALUES (1,'a')", insert_deduplication_token="t1", **SYNC)
    r.check("D: after 4 more inserts (window 3) the repeat of the first is written again: rows with k=1", 2, int(s.one("SELECT count() FROM d WHERE k=1")))

    s.q("CREATE TABLE e(k UInt64, v String) ENGINE=MergeTree ORDER BY k SETTINGS non_replicated_deduplication_window=100")
    for _ in range(2):
        s.q("INSERT INTO e VALUES (1,'same rows, no token')", **SYNC)
    r.check("E: two INSERTs of equal rows without a token: the second is dropped as a duplicate", 1, count("e"))

    s.multi("""CREATE TABLE j(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq SETTINGS non_replicated_deduplication_window=1000;
               CREATE TABLE j_fast(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq SETTINGS non_replicated_deduplication_window=1000;
               CREATE TABLE j_slow(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq SETTINGS non_replicated_deduplication_window=1000;
               CREATE MATERIALIZED VIEW j_mv1 TO j_fast AS SELECT seq, v FROM j;
               CREATE MATERIALIZED VIEW j_mv2 TO j_slow AS SELECT seq, v FROM j WHERE sleepEachRow(1)=0""")
    def slow():
        try:
            s.q("INSERT INTO j VALUES (1,'a'),(2,'b'),(3,'c')", insert_deduplication_token="unit-1", timeout=60, **SYNC)
        except Exception:  # noqa: BLE001
            pass
    th = threading.Thread(target=slow); th.start(); time.sleep(1.2)
    s.kill9(); th.join(); s.restart_after_kill()
    r.check("F: rows in [journal, fast view target, slow view target] after SIGKILL during the slow view", [3, 3, 0], [count("j"), count("j_fast"), count("j_slow")])
    s.q("INSERT INTO j VALUES (1,'a'),(2,'b'),(3,'c')", insert_deduplication_token="unit-1", timeout=60, **SYNC)
    r.check("F: the same INSERT again with the same token: the journal and the filled target are unchanged, the missing target is filled", [3, 3, 3], [count("j"), count("j_fast"), count("j_slow")])
    s.q("INSERT INTO j VALUES (1,'a'),(2,'b'),(3,'c')", insert_deduplication_token="unit-1", timeout=60, deduplicate_blocks_in_dependent_materialized_views=0, **SYNC)
    r.note("F: once more with deduplicate_blocks_in_dependent_materialized_views=0: rows in [journal, fast, slow]", [count("j"), count("j_fast"), count("j_slow")])
r.done()
