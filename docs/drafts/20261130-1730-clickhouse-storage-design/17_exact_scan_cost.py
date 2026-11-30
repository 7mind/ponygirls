#!/usr/bin/env python3
"""Question: what does the semantic leg cost as an exact scan (what `prefilter` is, experiment 05), by corpus size,
dimension and the share of the corpus in the query's scope?

Per case a table shaped as the design's `vectors_<dimension>` (no vector index) with ROWS random vectors, one per
source. Queries: the nearest 1000 sources by cosine distance over all rows, over a scope of 10 % and of 1 % of the
sources scattered evenly over the primary key, and over 10 % and 1 % that are contiguous in the primary key; the scope
is a `(source, stage) IN (...)` set, as the design's query has it. Median of 3 runs, default threads, and all rows
with 4 threads. For the largest case also: how many read streams the plan has for the contiguous 10 %, by default and
with the two thresholds below which a range is read by one thread set to 1. For one case also: reading the vectors without computing a distance, and the same table with 16 rows
per granule instead of the default.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/17_exact_scan_cost.py
"""
import statistics, time
import chlab

CASES = [(256, 400_000), (1024, 200_000), (2048, 100_000), (2048, 300_000)]
r = chlab.Report("17 cost of the exact semantic scan")
with chlab.server("scan", memory="24g") as s:
    r.note("server, max_threads by default", (s.version(), s.one("SELECT getSetting('max_threads')")))
    def load(t, dim, rows, settings=""):
        s.q(f"""CREATE TABLE {t}(namespace String, source String, stage String, ordinal UInt32, embedding Array(Float32))
                ENGINE=MergeTree ORDER BY (namespace, source, stage, ordinal) {settings}""")
        s.q(f"""INSERT INTO {t} SELECT 'ns', concat('s', leftPad(toString(number), 7, '0')), 'st', 0,
                  arrayMap(i -> toFloat32(cityHash64(number, i) % 2000) / 1000 - 1, range({dim})) FROM numbers({rows})""", async_insert=0, timeout=900, max_insert_threads=4)
        s.q(f"OPTIMIZE TABLE {t} FINAL", timeout=900)
    def measure(t, dim, rows):
        q = "[" + ",".join("%.3f" % (((i * 7919) % 2000) / 1000 - 1) for i in range(dim)) + "]"
        ids = "SELECT concat('s', leftPad(toString(number), 7, '0')), 'st' FROM numbers({n}) WHERE {cond}"
        scopes = {"all": "", "scattered 10 %": ids.format(n=rows, cond="number % 10 = 0"), "scattered 1 %": ids.format(n=rows, cond="number % 100 = 0"),
                  "contiguous 10 %": ids.format(n=rows // 10, cond="1"), "contiguous 1 %": ids.format(n=rows // 100, cond="1")}
        def run(scope, **settings):
            where = f"AND (source, stage) IN ({scopes[scope]})" if scopes[scope] else ""
            sql = f"SELECT source, min(cosineDistance(embedding, {q})) AS d FROM {t} WHERE namespace='ns' {where} GROUP BY source ORDER BY d, source LIMIT 1000"
            out = []
            for _ in range(3):
                t1 = time.perf_counter(); got = s.rows(sql, timeout=600, **settings); out.append((time.perf_counter() - t1) * 1000)
            return len(got), round(statistics.median(out))
        got = {name: run(name) for name in scopes}
        r.check(f"{t}: every query returned its window", [1000, 1000, min(1000, rows // 100), 1000, min(1000, rows // 100)], [got[n][0] for n in scopes])
        if (dim, rows) == CASES[-1]:
            low = dict(merge_tree_min_rows_for_concurrent_read=1, merge_tree_min_bytes_for_concurrent_read=1)
            def streams(**settings):
                plan = s.q(f"EXPLAIN PIPELINE SELECT source, min(cosineDistance(embedding, {q})) AS d FROM {t} WHERE namespace='ns' AND (source, stage) IN ({scopes['contiguous 10 %']}) GROUP BY source ORDER BY d, source LIMIT 1000", **settings)
                line = [l.strip() for l in plan.splitlines() if "MergeTreeSelect" in l][0]
                return int(line.split("\u00d7 ")[1].split()[0]) if "\u00d7" in line else 1
            r.note("thresholds below which a range is read by one thread [name, value]", s.rows("SELECT name, value FROM system.settings WHERE name IN ('merge_tree_min_rows_for_concurrent_read','merge_tree_min_bytes_for_concurrent_read') ORDER BY name"))
            r.check(f"{t}: the contiguous 10 % ({rows // 10} rows) is read by one stream by default", 1, streams())
            r.note(f"{t}: contiguous 10 %: read streams and ms with both thresholds at 1", (streams(**low), run("contiguous 10 %", **low)[1]))
        return {n: got[n][1] for n in scopes}, run("all", max_threads=4)[1]
    for dim, rows in CASES:
        t = f"v_{dim}_{rows}"; t0 = time.time()
        load(t, dim, rows)
        size = s.one(f"SELECT formatReadableSize(sum(bytes_on_disk)) FROM system.parts WHERE table='{t}' AND active")
        ms, four = measure(t, dim, rows)
        r.note(f"{dim} dimensions, {rows} vectors ({size} on disk, loaded in {time.time() - t0:.0f} s): ms by scope, default threads; all rows with 4 threads", f"{ms}; {four}")
        if (dim, rows) == (2048, 100_000):
            reads = []
            for _ in range(3):
                t1 = time.perf_counter(); s.q(f"SELECT sum(embedding[1]) FROM {t}"); reads.append((time.perf_counter() - t1) * 1000)
            r.note("2048 dimensions, 100000 vectors: ms to read every vector without computing a distance (median of 3)", round(statistics.median(reads)))
            load("v_small_granules", dim, rows, "SETTINGS index_granularity = 16, index_granularity_bytes = 0")
            small, _ = measure("v_small_granules", dim, rows)
            r.note("2048 dimensions, 100000 vectors, 16 rows per granule: ms by scope", small)
            s.q("DROP TABLE v_small_granules SYNC")
        s.q(f"DROP TABLE {t} SYNC")
r.done()
