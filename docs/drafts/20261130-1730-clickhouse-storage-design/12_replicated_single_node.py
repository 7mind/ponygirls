#!/usr/bin/env python3
"""Question: what of the commit step changes on ReplicatedMergeTree? One server with an embedded Keeper and one
replica: this shows the cost of the Keeper path and the behaviour of the token there, NOT a cluster (no second
replica, no replication lag, no quorum).

Steps: (A) the deduplication window that applies without any table setting; (B) WRITERS writers race for SLOTS tokens:
one block per token; (C) latency of COMMITS small synchronous INSERTs, each followed by a read on another connection.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/12_replicated_single_node.py
"""
import json, statistics, threading, time
import chlab

WRITERS, SLOTS, COMMITS = 8, 100, 500
r = chlab.Report("12 ReplicatedMergeTree on one node with an embedded Keeper")
with chlab.server("replicated", config=chlab.KEEPER) as s:
    r.note("server", s.version())
    r.note("A: defaults [name, value]", s.rows("SELECT name, value FROM system.merge_tree_settings WHERE name IN ('replicated_deduplication_window','replicated_deduplication_window_seconds') ORDER BY name"))
    s.q("CREATE TABLE log(seq UInt64, commit_id String, n UInt8) ENGINE=ReplicatedMergeTree('/clickhouse/tables/design/log','r1') ORDER BY (seq, n)")
    barrier = threading.Barrier(WRITERS)
    def writer(w):
        for k in range(1, SLOTS + 1):
            body = "".join(json.dumps({"seq": k, "commit_id": f"w{w}-k{k}", "n": n}) + "\n" for n in range(3))
            barrier.wait()
            s.request("INSERT INTO log FORMAT JSONEachRow", body, async_insert=0, insert_deduplication_token=f"seq-{k}")
    ts = [threading.Thread(target=writer, args=(w,)) for w in range(WRITERS)]
    [t.start() for t in ts]; [t.join() for t in ts]
    per = s.rows("SELECT seq, uniqExact(commit_id), count() FROM log GROUP BY seq")
    r.check(f"B: slots with exactly one block of 3 rows, of {SLOTS} raced by {WRITERS} writers", SLOTS, sum(1 for p in per if int(p[1]) == 1 and int(p[2]) == 3))
    lat, misses = [], 0
    for i in range(1, COMMITS + 1):
        body = "".join(json.dumps({"seq": 1000 + i, "commit_id": "c", "n": n}) + "\n" for n in range(3))
        t0 = time.perf_counter()
        s.request("INSERT INTO log FORMAT JSONEachRow", body, async_insert=0, insert_deduplication_token=f"seq-{1000 + i}")
        lat.append((time.perf_counter() - t0) * 1000)
        misses += int(s.one("SELECT max(seq) FROM log")) != 1000 + i
    r.check(f"C: reads that did not see the INSERT acknowledged just before, of {COMMITS}", 0, misses)
    r.note("C: INSERT latency ms p50 / p99 (a new HTTP connection per request)", "%.1f / %.1f" % (statistics.median(lat), sorted(lat)[int(len(lat) * .99)]))
r.done()
