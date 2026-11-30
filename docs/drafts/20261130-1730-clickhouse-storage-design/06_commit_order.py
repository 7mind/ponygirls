#!/usr/bin/env python3
"""Question: do the block numbers of a non-replicated MergeTree table order its commits?

A large INSERT (A) starts first; while its temporary part is being written, a one-row INSERT (B) starts and ends.
First hypothesis (2026-11-30, refuted by the first run): numbers are given when the write starts, so A gets the
smaller number although it becomes visible later. Observed, and then read in MergeTreeSink::commitPart: the number is
given at the commit, under the lock that also makes the part visible, so block numbers follow the order of commits.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/06_commit_order.py
"""
import threading, time
import chlab

r = chlab.Report("06 block numbers against commit order")
with chlab.server("order", memory="16g") as s:
    r.note("server", s.version())
    s.q("CREATE TABLE o(k UInt64, v String) ENGINE=MergeTree ORDER BY k")
    N = 30_000_000
    def big():
        s.q(f"INSERT INTO o SELECT number, toString(cityHash64(number)) FROM numbers({N})", async_insert=0,
            min_insert_block_size_rows=N * 2, min_insert_block_size_bytes=0, max_block_size=N * 2, max_insert_threads=1, max_memory_usage=0, timeout=600)
    def temporary():
        return s.exec("ls -d /var/lib/clickhouse/store/*/*/tmp_insert_* 2>/dev/null | xargs -r -n1 basename | tr '\\n' ' '")
    th = threading.Thread(target=big); th.start()
    tmp = ""
    for _ in range(2400):
        time.sleep(0.05); tmp = temporary()
        if tmp: break
    r.note("A: temporary part directory while A is being written", tmp)
    s.q("INSERT INTO o VALUES (18446744073709551615,'B')", async_insert=0)
    visible_mid = s.rows("SELECT name, rows FROM system.parts WHERE table='o' AND active ORDER BY name")
    r.note("parts visible after B was acknowledged, A still running", visible_mid)
    th.join()
    parts = s.rows("SELECT name, min_block_number, rows FROM system.parts WHERE table='o' AND active ORDER BY min_block_number")
    r.note("parts after A ended [name, block number, rows]", parts)
    a = [p for p in parts if int(p[2]) == N][0]; b = [p for p in parts if int(p[2]) == 1][0]
    r.check("A (started first, committed last) has the larger block number: numbers follow the order of commits", True, int(a[1]) > int(b[1]))
    r.check("B was visible while A was not", [[b[0], "1"]], [[p[0], str(p[1])] for p in visible_mid])
r.done()
