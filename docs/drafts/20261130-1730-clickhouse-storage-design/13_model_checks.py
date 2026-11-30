#!/usr/bin/env python3
"""Question: do the reads the recommended data model needs behave and cost as the design assumes?

A `control` table as in experiment 11, widened to COLUMNS typed columns, with HEADERS commits and KEYS keys of
VERSIONS versions each. Steps: (A) the head of the log by a reverse read of the primary key; (B) a point read of the
newest version at a snapshot; (C) the newest version of every key at a snapshot (the read that replaces FINAL), and
the same after versions were merged into one part; (D) a unit reads its own uncommitted rows: an overlay passed in
the statement, and a large one as external data in the request body; (E) a small INSERT into the wide table; (F) values the ports require to survive: NUL and other bytes
in a String through JSONEachRow, an expiry compared exactly as a decimal, the order of base64url ids; (G) the table
definitions of the design's section 5.1, read from the document and run as written.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/13_model_checks.py
"""
import json, statistics, time
import chlab

COLUMNS, HEADERS, KEYS, VERSIONS = 300, 1_000_000, 200_000, 3
r = chlab.Report("13 reads and writes of the recommended data model")
def ms(s, sql, n=20, **settings):
    out = []
    for _ in range(n):
        t0 = time.perf_counter(); s.q(sql, **settings); out.append((time.perf_counter() - t0) * 1000)
    return "%.1f / %.1f" % (statistics.median(out), max(out))
with chlab.server("model") as s:
    r.note("server", s.version())
    extra = ", ".join(f"c{i} {'String' if i % 3 == 0 else 'Int64' if i % 3 == 1 else 'Array(String)'}" for i in range(COLUMNS))
    s.q(f"""CREATE TABLE control(seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String, commit_id String, prev UInt64, {extra})
            ENGINE=MergeTree ORDER BY (kind, key, seq) SETTINGS non_replicated_deduplication_window=100000""")
    s.q(f"INSERT INTO control(seq, kind, key, commit_id, prev) SELECT number + 1, 'commit', leftPad(toString(number + 1), 20, '0'), toString(number), number FROM numbers({HEADERS})", async_insert=0)
    for v in range(VERSIONS):
        s.q(f"INSERT INTO control(seq, kind, key, deleted, body, c0, c1) SELECT {HEADERS // 2} + {v} * 1000 + number % 1000, 'source', concat('s', leftPad(toString(number), 7, '0')), number % 50 = 0 AND {v} = 2, toString({v}), 'x', number FROM numbers({KEYS})", async_insert=0)
    h = HEADERS
    head = "SELECT seq FROM control WHERE kind='commit' ORDER BY key DESC LIMIT 1"
    r.check("A: head of the log", HEADERS, int(s.one(head)))
    r.note(f"A: head of {HEADERS} headers by ORDER BY key DESC LIMIT 1, ms median / max", ms(s, head))
    r.note("A: the same by max(seq), ms median / max", ms(s, "SELECT max(seq) FROM control WHERE kind='commit'"))
    point = f"SELECT body FROM control WHERE kind='source' AND key='s0123456' AND seq <= {h} ORDER BY seq DESC LIMIT 1"
    r.check("B: newest version of one key at the snapshot", "2", s.one(point))
    r.check("B: the same key at an earlier snapshot (before its second version)", "0", s.one(point.replace(f"seq <= {h}", f"seq <= {HEADERS // 2 + 999}")))
    r.note("B: point read, ms median / max", ms(s, point))
    live = f"SELECT count() FROM (SELECT key, argMax(deleted, seq) AS d FROM control WHERE kind='source' AND seq <= {h} GROUP BY key) WHERE NOT d"
    r.check("C: keys whose newest version at the snapshot is not deleted", KEYS - KEYS // 50, int(s.one(live)))
    r.note(f"C: newest version of {KEYS} keys with {VERSIONS} versions each, ms median / max", ms(s, live, 5))
    s.q("OPTIMIZE TABLE control FINAL", timeout=600)
    r.check("C: the same after a merge into one part (a plain MergeTree keeps every version)", KEYS - KEYS // 50, int(s.one(live)))
    r.check("C: the same at an earlier snapshot after the merge", KEYS, int(s.one(live.replace(f"seq <= {h}", f"seq <= {HEADERS // 2 + 1999}"))))

    overlay = json.dumps({"seq": h + 1, "kind": "source", "key": "s0123456", "deleted": 0, "body": "mine"}) + "\n" + json.dumps({"seq": h + 1, "kind": "source", "key": "new-key", "deleted": 0, "body": "mine too"})
    own = f"""SELECT key, argMax(body, seq) FROM (
                SELECT seq, key, body FROM control WHERE kind='source' AND key IN ('s0123456','new-key','s0000001') AND seq <= {h}
                UNION ALL SELECT seq, key, body FROM format(JSONEachRow, 'seq UInt64, kind String, key String, deleted UInt8, body String', {{overlay:String}}) WHERE kind='source')
              GROUP BY key ORDER BY key"""
    r.check("D: a read that sees committed rows at the snapshot and the unit's own rows", [["new-key", "mine too"], ["s0000001", "2"], ["s0123456", "mine"]], s.rows(own, param_overlay=overlay.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")))   # a String parameter is read in the escaped (TSV) form

    # D2. A large overlay does not fit a URL: sent as external data in the body of the request (multipart).
    big = "".join(json.dumps({"seq": h + 1, "kind": "source", "key": "o%07d" % i, "deleted": 0, "body": "mine"}) + "\n" for i in range(100_000))
    boundary = "designboundary"
    body = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"overlay\"; filename=\"overlay\"\r\n\r\n" + big + f"\r\n--{boundary}--\r\n").encode()
    params = {"query": f"SELECT count(), countIf(b = 'mine') FROM (SELECT key, argMax(body, seq) AS b FROM (SELECT seq, key, body FROM control WHERE kind='source' AND seq <= {h} UNION ALL SELECT seq, key, body FROM overlay WHERE kind='source') GROUP BY key) FORMAT JSONCompact",
              "overlay_structure": "seq UInt64, kind String, key String, deleted UInt8, body String", "overlay_format": "JSONEachRow"}
    import urllib.parse, urllib.request
    req = urllib.request.Request(f"http://127.0.0.1:{s.port}/?" + urllib.parse.urlencode(params), data=body, method="POST", headers={**s.headers(), "Content-Type": f"multipart/form-data; boundary={boundary}"})
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=120) as resp:
        got = json.loads(resp.read())["data"][0]
    r.check(f"D2: a set read over the committed rows and an overlay of 100 000 rows ({len(big) // 1048576} MiB) sent as external data: keys, keys whose newest version is the unit's own", [KEYS + 100_000, 100_000], [int(got[0]), int(got[1])])
    r.note("D2: ms for that read", round((time.perf_counter() - t0) * 1000))

    lat = []
    for i in range(300):
        body = "".join(json.dumps({"seq": h + 2 + i, "kind": "source", "key": f"w{i}-{n}", "body": "b", "c0": "x", "c1": n, "c2": ["a", "b"]}) + "\n" for n in range(8))
        t0 = time.perf_counter(); s.request("INSERT INTO control FORMAT JSONEachRow", body, async_insert=0, max_threads=1, max_insert_threads=1, insert_deduplication_token=f"slot-{h + 2 + i}"); lat.append((time.perf_counter() - t0) * 1000)
    r.note(f"E: INSERT of 8 rows into the table of {COLUMNS + 7} columns, ms median / max (max_threads=1, a new connection per request, no fsync)", "%.1f / %.1f" % (statistics.median(lat), max(lat)))

    s.q("CREATE TABLE bytes(k UInt8, v String, expires Decimal(76, 38)) ENGINE=MergeTree ORDER BY k")
    odd = "a\u0000b\u00e9\U0001f600\"\\\n\tz"
    s.q("INSERT INTO bytes FORMAT JSONEachRow", json.dumps({"k": 1, "v": odd, "expires": "4102444800.00000000000000000000000000000000000001"}), async_insert=0)
    r.check("F: a String with NUL, non-ASCII, a quote, a backslash, a newline, read back through JSON", ascii(odd), ascii(json.loads(s.q("SELECT v FROM bytes FORMAT JSONEachRow"))["v"]))
    r.check("F: its length in bytes as the server holds it", len(odd.encode()), int(s.one("SELECT length(v) FROM bytes")))
    r.check("F: an expiry 1e-38 above the query's now is later, 0 above is not", [1, 0], [int(s.one("SELECT expires > toDecimal256('4102444800', 38) FROM bytes")), int(s.one("SELECT expires > toDecimal256('4102444800.00000000000000000000000000000000000001', 38) FROM bytes"))])
    r.check("F: ids ordered by their base64url form without padding", [["YQ", "a"], ["YWI", "ab"], ["Yg", "b"]], s.rows("SELECT base64URLEncode(x) AS e, x FROM (SELECT arrayJoin(['b','ab','a']) AS x) ORDER BY e"))
    words = ["z", "Z", "\u00e9", "a\u0000", "a", "\U0001f600", "\u4e2d"]
    s.q("CREATE TABLE ord(x String) ENGINE=MergeTree ORDER BY tuple()")
    s.q("INSERT INTO ord FORMAT JSONEachRow", "".join(json.dumps({"x": w}) + "\n" for w in words), async_insert=0)
    r.check("F: ORDER BY of a String is the order of its UTF-8 bytes (what a C collation gives)", [ascii(w) for w in sorted(words, key=lambda w: w.encode())], [ascii(json.loads(l)["x"]) for l in s.q("SELECT x FROM ord ORDER BY x FORMAT JSONEachRow").splitlines()])
    r.check("F: length() counts bytes and position() finds bytes: of 'a\u00e9\U0001f600b'", [8, 8], [int(x) for x in s.rows("SELECT length('a\u00e9\U0001f600b'), position('a\u00e9\U0001f600b', 'b')")[0]])

    # G. The two statements of section 5.1 of the design, read from the document and run as written.
    import os, re
    doc = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "20261130-1730-clickhouse-storage-design.md")).read()
    ddl = re.search(r"### 5\.1 Tables.*?```sql\n(.*?)```", doc, re.S).group(1)
    ddl = "\n".join(l.split("--")[0] for l in ddl.splitlines()).replace("<db>", "design51")
    s.q("CREATE DATABASE design51")
    for statement in [x.strip() for x in ddl.split(";") if x.strip()]:
        s.q(statement, database="design51")
    r.check("G: tables the design's statements created", [["control"], ["head_chunks"], ["incarnation"], ["vectors_64"]], s.rows("SELECT name FROM system.tables WHERE database='design51' ORDER BY name"))
    row = lambda seq, kind, key, void=0: dict(seq=seq, kind=kind, key=key, deleted=0, body="b", commit_id="c%d" % seq, prev=seq - 1, void=void, writer="w", issued_at=s.one("SELECT toString(now64(3))"), valid_until="2299-12-31 00:00:00.000")
    block = lambda seq, void=0: "".join(json.dumps(x) + "\n" for x in ([row(seq, "commit", "%020d" % seq, void)] + ([] if void else [row(seq, "item", "k")])))
    def put(seq, void=0):
        try:
            s.request("INSERT INTO control FORMAT JSONEachRow", block(seq, void), database="design51", async_insert=0, max_threads=1, max_insert_threads=1, insert_deduplication_token="slot-%d" % seq); return "accepted"
        except chlab.HttpError as e:
            return e.body.split("Constraint `")[1].split("`")[0] if "Constraint `" in e.body else e.body[:120]
    r.check("G: a block of a writer that has not registered", "registered", put(1))
    s.q("INSERT INTO incarnation VALUES ('w', 1)", database="design51")
    r.check("G: the same block after the writer registered; then a void header in slot 2 and a commit in slot 3", ["accepted", "accepted", "accepted"], [put(1), put(2, void=1), put(3)])
    r.check("G: the newest version of the item at snapshot 3 and at snapshot 2", [["c3"], ["c1"]], [s.rows("SELECT commit_id FROM control WHERE kind='item' AND key='k' AND seq <= %d ORDER BY seq DESC LIMIT 1" % h3, database="design51")[0] for h3 in (3, 2)])
    # Collection (5.8): a superseded version is removed by a lightweight delete in lightweight_update mode; headers stay.
    s.q("DELETE FROM control WHERE kind='item' AND key='k' AND seq = 1", database="design51", lightweight_delete_mode="lightweight_update")
    r.check("G: after the superseded version was collected: versions of the item, headers (the void one included)", [[[3]], [[1], [2], [3]]], [s.rows("SELECT seq FROM control WHERE kind='item' ORDER BY seq", database="design51"), s.rows("SELECT seq FROM control WHERE kind='commit' ORDER BY seq", database="design51")])
r.done()
