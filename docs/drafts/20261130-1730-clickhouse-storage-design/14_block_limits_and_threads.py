#!/usr/bin/env python3
"""Questions: (1) up to what size is the body of one HTTP INSERT one block, and so one atomic part? (2) what do the
thread settings cost a one-row INSERT on a host with many cores?

Steps: (A) the settings that cut blocks; (B) with merges stopped, bodies of growing size and row count: how many
parts each INSERT made; (C) a one-row INSERT timed inside the server (elapsed_ns of X-ClickHouse-Summary) with the
default thread settings, with max_insert_threads = 1, with max_threads = 1, and with both.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/14_block_limits_and_threads.py
"""
import json, statistics
import chlab

r = chlab.Report("14 block limits of one INSERT; thread settings")
with chlab.server("limits", memory="16g") as s:
    r.note("server", s.version())
    r.note("A: settings [name, value]", s.rows("SELECT name, value FROM system.settings WHERE name IN ('max_insert_block_size_rows','max_insert_block_size_bytes','min_insert_block_size_rows','min_insert_block_size_bytes','input_format_parallel_parsing','min_chunk_bytes_for_parallel_parsing','max_threads','max_insert_threads') ORDER BY name"))
    s.q("CREATE TABLE b(k UInt64, v String) ENGINE=MergeTree ORDER BY k")
    s.q("SYSTEM STOP MERGES b")
    def parts_after(rows, width, **settings):
        before = int(s.one("SELECT count() FROM system.parts WHERE table='b' AND active"))
        pad = "x" * width
        body = "".join('{"k":%d,"v":"%s"}\n' % (i, pad) for i in range(rows))
        s.request("INSERT INTO b FORMAT JSONEachRow", body, async_insert=0, timeout=600, **settings)
        return int(s.one("SELECT count() FROM system.parts WHERE table='b' AND active")) - before, round(len(body) / 1048576)
    r.check("B: 200 000 rows, 44 MiB body (several chunks of the parallel parser): parts", 1, parts_after(200_000, 200)[0])
    r.check("B: 1 000 000 rows, 124 MiB body (below both limits): parts", 1, parts_after(1_000_000, 100)[0])
    made, size = parts_after(1_100_000, 100)
    r.check(f"B: 1 100 000 rows, {size} MiB body (above max_insert_block_size_rows): more than one part", True, made > 1)
    r.note("B: parts that INSERT made", made)
    made, size = parts_after(450_000, 700)
    r.note(f"B: 450 000 rows, {size} MiB body (above min_insert_block_size_bytes, below the row limit): parts", made)
    made, size = parts_after(200_000, 200, max_threads=1, max_insert_threads=1)
    r.check("B: 200 000 rows with max_threads = 1, max_insert_threads = 1: parts", 1, made)

    s.q("CREATE TABLE t(k UInt64, v String) ENGINE=MergeTree ORDER BY k")
    def inside(**settings):
        out = []
        for i in range(200):
            _, h, _ = s.request("INSERT INTO t FORMAT JSONEachRow", json.dumps({"k": i, "v": "x"}), async_insert=0, **settings)
            out.append(int(json.loads(h["X-ClickHouse-Summary"])["elapsed_ns"]) / 1e6)
        return round(statistics.median(out), 2)
    r.note("C: threads the server derives from this machine [max_threads, max_insert_threads]", [s.one("SELECT getSetting('max_threads')"), s.one("SELECT getSetting('max_insert_threads')")])
    r.note("C: one-row INSERT inside the server, ms median: default thread settings", inside())
    r.note("C: with max_insert_threads = 1", inside(max_insert_threads=1))
    r.note("C: with max_threads = 1", inside(max_threads=1))
    r.note("C: with both at 1", inside(max_threads=1, max_insert_threads=1))
r.done()
