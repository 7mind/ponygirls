#!/usr/bin/env python3
"""Question: how many writing units of work per second does one writer queue carry, when a unit is counted from its
opening read to its acknowledged commit, with the reads a service makes in between?

Tables as in the design's section 5.1 (read from the document), `fsync` of every part, one keep-alive connection, one
thread per statement. Three units, each run UNITS times one after another, as the queue of one process would:
  pull   - Blabber's `seen`: open, 1 point read, commit of 1 row version, read-back (4 statements);
  commit - a Haystack item commit: open, 4 point reads (recorded outcome, current item, the source's head, the
           owner's preference), 3 chunks staged, commit of 6 row versions, read-back (8 statements). The reads are
           those of `PostgresItemRepository.commit` and `PostgresRetrieval.put` as I read them;
  post   - a Blabber post: open, 5 point reads (room, participant, session, request, source), the room's 20
           participants as a set, 1 chunk staged, commit of 4 row versions, read-back (10 statements). Assumed from
           the primitives of `ChatTransaction`; `ChatService.post` was not traced through its helpers.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/16_unit_throughput.py [units]
"""
import http.client, json, os, re, statistics, sys, time, urllib.parse
import chlab

UNITS = int(sys.argv[1]) if len(sys.argv) > 1 else 300
FOREVER = "2299-12-31 00:00:00.000"
ONE = dict(max_threads=1, max_insert_threads=1)
r = chlab.Report(f"16 writing units per second through one queue ({UNITS} units of each kind)")
with chlab.server("units") as s:
    r.note("server", s.version())
    doc = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "20261130-1730-clickhouse-storage-design.md")).read()
    ddl = re.search(r"### 5\.1 Tables.*?```sql\n(.*?)```", doc, re.S).group(1)
    for statement in [x.strip() for x in "\n".join(l.split("--")[0] for l in ddl.splitlines()).replace("<db>", "default").split(";") if x.strip()]:
        s.q(statement)
    s.q("INSERT INTO incarnation VALUES ('w', 1)")
    r.check("the commit table syncs every part", [["fsync_after_insert", "1"], ["fsync_part_directory", "1"]], [[n, v] for n, v in re.findall(r"(fsync_\w+) = (\d)", s.one("SELECT create_table_query FROM system.tables WHERE name='control'"))])

    conn = http.client.HTTPConnection("127.0.0.1", s.port, timeout=60)
    spent = {}
    def call(what, sql, body=None, **settings):
        params = {k: str(v) for k, v in {**ONE, **settings}.items()}
        if body is not None: params["query"] = sql
        t0 = time.perf_counter()
        conn.request("POST", "/?" + urllib.parse.urlencode(params), body=(body if body is not None else sql).encode(), headers=s.headers())
        resp = conn.getresponse(); data = resp.read().decode()
        spent.setdefault(what, []).append((time.perf_counter() - t0) * 1000)
        if resp.status != 200: raise chlab.HttpError(resp.status, data)
        return data.strip()
    def open_unit():
        h, stamp = call("open", "SELECT ifNull((SELECT seq FROM control WHERE kind='commit' ORDER BY key DESC LIMIT 1), 0), toString(now64(3)) FORMAT TSV").split("\t")
        return int(h), stamp
    def point(h, kind, key):
        return call("point read", f"SELECT body FROM control WHERE kind='{kind}' AND key='{key}' AND seq <= {h} ORDER BY seq DESC LIMIT 1 FORMAT TSV")
    def commit(h, stamp, rows):
        k = h + 1; head = dict(commit_id=f"c{k}", prev=h, void=0, writer="w", issued_at=stamp, valid_until=FOREVER)
        block = [dict(seq=k, kind="commit", key=f"{k:020d}", **head)] + [dict(seq=k, kind=kind, key=key, body=body, **head) for kind, key, body in rows]
        call("commit INSERT", "INSERT INTO control FORMAT JSONEachRow", "".join(json.dumps(x) + "\n" for x in block), async_insert=0, insert_deduplication_token=f"slot-{k}")
        if call("read-back", f"SELECT commit_id FROM control WHERE kind='commit' AND key='{k:020d}' FORMAT TSV") != f"c{k}": raise AssertionError("slot not ours")
    def stage(rows):
        call("staged INSERT", "INSERT INTO head_chunks FORMAT JSONEachRow", "".join(json.dumps(x) + "\n" for x in rows), async_insert=0)

    # State to read: 5000 items with their sources and recorded requests, 50 rooms of 20 participants, 200 sessions.
    h, stamp = open_unit()
    seed = [("item", f"i{i:05d}", "x" * 300) for i in range(5000)] + [("source", f"i{i:05d}", "x" * 200) for i in range(5000)] + [("request", f"q{i:05d}", "x" * 100) for i in range(5000)] \
         + [("room", f"r{i:02d}", "x" * 100) for i in range(50)] + [("participant", f"r{i:02d}/p{j:02d}", "x" * 200) for i in range(50) for j in range(20)] + [("session", f"u{i:03d}", "x" * 100) for i in range(200)] + [("preference", f"u{i:03d}", "1") for i in range(200)]
    commit(h, stamp, seed); spent.clear()

    def pull(n):
        h, stamp = open_unit(); point(h, "participant", f"r{n % 50:02d}/p{n % 20:02d}")
        commit(h, stamp, [("participant", f"r{n % 50:02d}/p{n % 20:02d}", "y" * 200)])
    def item_commit(n):
        h, stamp = open_unit(); key = f"i{n % 5000:05d}"
        point(h, "request", f"new-{n}"); point(h, "item", key); point(h, "source", key); point(h, "preference", f"u{n % 200:03d}")
        stage([dict(namespace="ns", source=key, stage=f"st-{n}", ordinal=o, chunk_id=f"c{o}", body="some words of a chunk " * 20) for o in range(3)])
        commit(h, stamp, [("request", f"new-{n}", "x" * 100), ("item", key, "y" * 300), ("revision", f"{key}/{n}", "y" * 300), ("search", key, "y" * 200), ("source", key, f"st-{n}"), ("job", f"j-{n}", "queued")])
    def post(n):
        h, stamp = open_unit(); room = f"r{n % 50:02d}"
        point(h, "room", room); point(h, "participant", f"{room}/p{n % 20:02d}"); point(h, "session", f"u{n % 200:03d}"); point(h, "request", f"post-{n}"); point(h, "source", f"{room}/{n}")
        got = call("set read", f"SELECT key, argMax(body, seq) FROM control WHERE kind='participant' AND startsWith(key, '{room}/') AND seq <= {h} GROUP BY key FORMAT TSV")
        if len(got.splitlines()) != 20: raise AssertionError("participants of the room")
        stage([dict(namespace="ns", source=f"{room}/{n}", stage=f"m-{n}", ordinal=0, chunk_id="c0", body="the body of a message " * 5)])
        commit(h, stamp, [("message", f"{room}/{n:08d}", "y" * 300), ("room", room, "y" * 100), ("participant", f"{room}/p{n % 20:02d}", "y" * 200), ("source", f"{room}/{n}", f"m-{n}")])

    for name, unit, statements in (("pull", pull, 4), ("commit", item_commit, 8), ("post", post, 10)):
        times = []
        for n in range(UNITS):
            t0 = time.perf_counter(); unit(n); times.append((time.perf_counter() - t0) * 1000)
        r.note(f"{name}: {statements} statements per unit; ms per unit p50 / p95 / mean; units per second",
               "%.1f / %.1f / %.1f; %.0f" % (statistics.median(times), sorted(times)[int(len(times) * .95)], statistics.mean(times), 1000 / statistics.mean(times)))
    r.note("ms median per statement, by kind", {k: round(statistics.median(v), 1) for k, v in spent.items()})
    r.check("every unit committed (head of the log)", 1 + 3 * UNITS, open_unit()[0])
r.done()
