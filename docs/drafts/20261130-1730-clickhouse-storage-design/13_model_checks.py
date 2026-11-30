#!/usr/bin/env python3
"""Question: do the reads the recommended data model needs behave and cost as the design assumes?

A `control` table as in experiment 11, widened to COLUMNS typed columns, with HEADERS commits and KEYS keys of
VERSIONS versions each. Steps: (A) the head of the log by a reverse read of the primary key; (B) a point read of the
newest version at a snapshot; (C) the newest version of every key at a snapshot (the read that replaces FINAL), and
the same after versions were merged into one part; (D) a unit reads its own uncommitted rows: an overlay passed in
the statement; (E) a small INSERT into the wide table; (F) values the ports require to survive: NUL and other bytes
in a String through JSONEachRow, an expiry compared exactly as a decimal, the order of base64url ids.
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
r.done()
