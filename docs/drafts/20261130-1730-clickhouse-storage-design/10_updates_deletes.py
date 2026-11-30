#!/usr/bin/env python3
"""Question: what does changing or removing one row cost, by each of ClickHouse's ways, at the rate of a transactional
service (one row at a time), and what does a reader have to do to see the current row?

A table of ROWS rows. Steps: (A) a new version of a row as an INSERT into ReplacingMergeTree: what a read sees with
and without FINAL, and the latency of a point read and of a count with FINAL; (B) lightweight UPDATE (patch parts);
(C) lightweight DELETE in its default mode and in the patch-part mode; (D) a mutation (ALTER TABLE ... UPDATE) waited
for; (E) what the parts look like afterwards.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/10_updates_deletes.py
"""
import statistics, time
import chlab

ROWS, N = 2_000_000, 100
r = chlab.Report("10 updates and deletes")
def lat(s, statements, **settings):
    out = []
    for sql in statements:
        t0 = time.perf_counter(); s.q(sql, **settings); out.append((time.perf_counter() - t0) * 1000)
    return "%.1f / %.1f" % (statistics.median(out), max(out))
with chlab.server("upd") as s:
    r.note("server", s.version())
    r.note("settings [name, value, tier]", s.rows("SELECT name, value, tier FROM system.settings WHERE name IN ('enable_lightweight_update','lightweight_delete_mode','lightweight_deletes_sync','mutations_sync','apply_patch_parts') ORDER BY name"))
    s.multi("""CREATE TABLE rep(k UInt64, v String, ver UInt64, deleted UInt8) ENGINE=ReplacingMergeTree(ver, deleted) ORDER BY k;
               CREATE TABLE mt(k UInt64, v String) ENGINE=MergeTree ORDER BY k SETTINGS enable_block_number_column=1, enable_block_offset_column=1""")
    s.q(f"INSERT INTO rep SELECT number, 'v0', 1, 0 FROM numbers({ROWS})", async_insert=0)
    s.q(f"INSERT INTO mt SELECT number, 'v0' FROM numbers({ROWS})", async_insert=0)
    s.q("OPTIMIZE TABLE rep FINAL"); s.q("OPTIMIZE TABLE mt FINAL")

    r.note("A: INSERT of a new version of one row, ms median / max of %d" % N, lat(s, [f"INSERT INTO rep VALUES ({i * 1000},'v1',2,0)" for i in range(N)], async_insert=0))
    s.q("INSERT INTO rep VALUES (5,'gone',2,1)", async_insert=0)
    r.check("A: versions of row 1000 read without FINAL, and with FINAL", [2, 1], [int(s.one("SELECT count() FROM rep WHERE k=1000")), int(s.one("SELECT count() FROM rep FINAL WHERE k=1000"))])
    r.check("A: the row marked deleted, read with FINAL", 0, int(s.one("SELECT count() FROM rep FINAL WHERE k=5")))
    r.check("A: count of the table without FINAL and with FINAL", [ROWS + N + 1, ROWS - 1], [int(s.one("SELECT count() FROM rep")), int(s.one("SELECT count() FROM rep FINAL"))])
    r.note("A: point read with FINAL, ms median / max", lat(s, [f"SELECT v FROM rep FINAL WHERE k={i * 1000}" for i in range(N)]))
    r.note("A: count() with FINAL over %d rows, ms median / max" % ROWS, lat(s, ["SELECT count() FROM rep FINAL"] * 5))
    r.note("A: count() without FINAL, ms median / max", lat(s, ["SELECT count() FROM rep"] * 5))

    r.note("B: lightweight UPDATE of one row, ms median / max of %d" % N, lat(s, [f"UPDATE mt SET v='v1' WHERE k={i * 1000}" for i in range(N)]))
    r.check("B: an updated row read right after the last UPDATE", "v1", s.one(f"SELECT v FROM mt WHERE k={(N - 1) * 1000}"))
    r.note("B: parts of the table [kind, count]", s.rows("SELECT if(startsWith(name,'patch'),'patch','data'), count() FROM system.parts WHERE table='mt' AND active GROUP BY 1 ORDER BY 1"))
    r.note("C: lightweight DELETE of one row, default mode (%s), ms median / max of 20" % s.one("SELECT value FROM system.settings WHERE name='lightweight_delete_mode'"),
           lat(s, [f"DELETE FROM mt WHERE k={i * 1000 + 1}" for i in range(20)]))
    r.note("C: lightweight DELETE of one row, lightweight_delete_mode=lightweight_update, ms median / max of %d" % N,
           lat(s, [f"DELETE FROM mt WHERE k={i * 1000 + 2}" for i in range(N)], lightweight_delete_mode="lightweight_update"))
    r.check("C: rows left", ROWS - 20 - N, int(s.one("SELECT count() FROM mt")))
    r.note("D: ALTER TABLE ... UPDATE of one row with mutations_sync=1, ms median / max of 5", lat(s, [f"ALTER TABLE mt UPDATE v='v2' WHERE k={i * 1000 + 3}" for i in range(5)], mutations_sync=1))
    r.note("E: parts of the table [kind, count]", s.rows("SELECT if(startsWith(name,'patch'),'patch','data'), count() FROM system.parts WHERE table='mt' AND active GROUP BY 1 ORDER BY 1"))
    r.note("E: point read after the changes, ms median / max", lat(s, [f"SELECT v FROM mt WHERE k={i * 1000}" for i in range(N)]))
r.done()
