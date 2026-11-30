#!/usr/bin/env python3
"""Question: what does one small synchronous INSERT (one unit of work) cost, how many parts do many of them leave, and
does a read that follows an acknowledged INSERT see it?

One writer, one keep-alive HTTP connection, COMMITS inserts of ROWS rows each, one after another; after each
acknowledgement a second connection reads max(seq). Variants: default table; fsync of every part; a deduplication
window with a token per insert; the same with two materialized views (a journal with two derived tables).
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/03_small_commits.py [commits]
"""
import http.client, json, statistics, sys, time, urllib.parse
import chlab

COMMITS = int(sys.argv[1]) if len(sys.argv) > 1 else 1500
ROWS = 8
# One thread per statement: with the default (one per core) a one-block INSERT took 5.9 ms inside the server of a
# 128-core host and 1.3 ms with max_threads=1 (measured 2026-11-30); the Docker runs have 4 CPUs.
THREADS = 1

class Conn:
    def __init__(self, s):
        self.s, self.c = s, http.client.HTTPConnection("127.0.0.1", s.port, timeout=60)
    def post(self, sql, body=None, **settings):
        params = {k: str(v) for k, v in settings.items()}
        if body is not None:
            params["query"] = sql
        self.c.request("POST", "/?" + urllib.parse.urlencode(params), body=(body if body is not None else sql).encode(),
                       headers=self.s.headers())
        resp = self.c.getresponse(); data = resp.read().decode()
        if resp.status != 200:
            raise chlab.HttpError(resp.status, data)
        return data.strip()

def pct(xs, p):
    xs = sorted(xs); return xs[min(len(xs) - 1, int(len(xs) * p))]

def run(s, r, name, ddl, settings, token):
    s.multi(ddl)
    w, rd = Conn(s), Conn(s)
    lat, rlat, misses, max_parts = [], [], 0, 0
    t0 = time.time()
    for i in range(1, COMMITS + 1):
        body = "".join(json.dumps({"seq": i, "kind": k, "payload": "x" * 200}) + "\n" for k in range(ROWS))
        extra = dict(settings); 
        if token: extra["insert_deduplication_token"] = f"{name}-{i}"
        a = time.perf_counter()
        w.post(f"INSERT INTO {name} FORMAT JSONEachRow", body, async_insert=0, max_threads=THREADS, max_insert_threads=1, **extra)
        b = time.perf_counter()
        seen = int(rd.post(f"SELECT max(seq) FROM {name}", max_threads=THREADS))
        c = time.perf_counter()
        lat.append((b - a) * 1000); rlat.append((c - b) * 1000); misses += seen != i
        if i % 100 == 0:
            max_parts = max(max_parts, int(rd.post(f"SELECT count() FROM system.parts WHERE table='{name}' AND active")))
    wall = time.time() - t0
    parts = int(rd.post(f"SELECT count() FROM system.parts WHERE table='{name}' AND active"))
    r.check(f"{name}: reads that did not see the INSERT acknowledged just before, of {COMMITS}", 0, misses)
    r.note(f"{name}: INSERT latency ms p50/p95/p99/max", "%.1f / %.1f / %.1f / %.1f" % (statistics.median(lat), pct(lat, .95), pct(lat, .99), max(lat)))
    r.note(f"{name}: read latency ms p50/p99", "%.1f / %.1f" % (statistics.median(rlat), pct(rlat, .99)))
    r.note(f"{name}: commits per second (with the read after each), active parts at most (sampled) / at the end", "%.0f, %d / %d" % (COMMITS / wall, max_parts, parts))

r = chlab.Report(f"03 small commits: {COMMITS} inserts of {ROWS} rows")
with chlab.server("commits") as s:
    r.note("server", s.version())
    cols = "(seq UInt64, kind UInt8, payload String)"
    r.note("max_threads the server would use by default, and the one used here", (s.one("SELECT getSetting('max_threads')"), THREADS))
    THREADS = 0
    run(s, r, "c_threads_default", f"CREATE TABLE c_threads_default{cols} ENGINE=MergeTree ORDER BY (kind, seq)", {}, False)
    THREADS = 1
    run(s, r, "c_default", f"CREATE TABLE c_default{cols} ENGINE=MergeTree ORDER BY (kind, seq)", {}, False)
    run(s, r, "c_fsync", f"CREATE TABLE c_fsync{cols} ENGINE=MergeTree ORDER BY (kind, seq) SETTINGS fsync_after_insert=1, fsync_part_directory=1", {}, False)
    run(s, r, "c_dedup", f"CREATE TABLE c_dedup{cols} ENGINE=MergeTree ORDER BY (kind, seq) SETTINGS non_replicated_deduplication_window=10000", {}, True)
    run(s, r, "c_dedup_fsync", f"CREATE TABLE c_dedup_fsync{cols} ENGINE=MergeTree ORDER BY (kind, seq) SETTINGS non_replicated_deduplication_window=10000, fsync_after_insert=1, fsync_part_directory=1", {}, True)
    run(s, r, "c_views", f"""CREATE TABLE c_views{cols} ENGINE=MergeTree ORDER BY (kind, seq) SETTINGS non_replicated_deduplication_window=10000;
        CREATE TABLE c_views_a{cols} ENGINE=ReplacingMergeTree(seq) ORDER BY kind SETTINGS non_replicated_deduplication_window=10000;
        CREATE TABLE c_views_b{cols} ENGINE=MergeTree ORDER BY seq SETTINGS non_replicated_deduplication_window=10000;
        CREATE MATERIALIZED VIEW c_views_mva TO c_views_a AS SELECT * FROM c_views WHERE kind<4;
        CREATE MATERIALIZED VIEW c_views_mvb TO c_views_b AS SELECT * FROM c_views WHERE kind>=4""", {}, True)
    time.sleep(20)
    r.note("active parts 20 s after the last insert [table, parts]", s.rows("SELECT table, count() FROM system.parts WHERE active AND table LIKE 'c\\_%' GROUP BY table ORDER BY table"))
    r.note("merges recorded in system.part_log would need its configuration; parts ever created per table [table, parts]", s.rows("SELECT table, count() FROM system.parts WHERE table LIKE 'c\\_%' GROUP BY table ORDER BY table"))
r.done()
