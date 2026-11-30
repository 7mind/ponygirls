#!/usr/bin/env python3
"""Question: what does an HTTP client know about a synchronous INSERT it stopped waiting for, and what does a body cut
short leave?

Steps: (A) the client times out after 1 s while the server still works on the INSERT (a slow materialized view): the
rows appear afterwards; (B) the connection closes after a part of a body announced by Content-Length; (C) a chunked
body cut at a row boundary without the final chunk; (D) the same with wait_end_of_query=1.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/07_http_timeout.py
"""
import socket, time, urllib.parse
import chlab

r = chlab.Report("07 HTTP: timeouts and cut bodies")

def raw(s, sql, head_extra, payload, settings="async_insert=0"):
    q = urllib.parse.quote(sql)
    c = socket.create_connection(("127.0.0.1", s.port), timeout=10)
    auth = "".join(f"{k}: {v}\r\n" for k, v in s.headers().items())
    c.sendall((f"POST /?query={q}&{settings} HTTP/1.1\r\nHost: localhost\r\n{auth}{head_extra}\r\n").encode() + payload)
    time.sleep(0.5)
    c.close()   # the client dies: no more bytes, no final chunk

with chlab.server("http") as s:
    r.note("server", s.version())
    count = lambda t: int(s.one(f"SELECT count() FROM {t}"))
    s.multi("""CREATE TABLE h(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq;
               CREATE TABLE h_state(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq;
               CREATE MATERIALIZED VIEW h_mv TO h_state AS SELECT seq, v FROM h WHERE sleepEachRow(1)=0""")
    t0 = time.time(); outcome = "acknowledged"
    try:
        s.q("INSERT INTO h VALUES (1,'a'),(2,'b'),(3,'c')", async_insert=0, timeout=1)
    except Exception as e:  # noqa: BLE001
        outcome = type(e).__name__
    r.check("A: what the client gets after its 1 s timeout", "TimeoutError", outcome)
    r.note("A: rows in [source, view target] right after the timeout", [count("h"), count("h_state")])
    time.sleep(4)
    r.check("A: rows in [source, view target] 4 s later: the server finished the INSERT the client gave up", [3, 3], [count("h"), count("h_state")])

    s.q("CREATE TABLE b(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq")
    rows = b"".join(b'{"seq":%d,"v":"row"}\n' % i for i in range(1, 11))
    half = b"".join(b'{"seq":%d,"v":"row"}\n' % i for i in range(1, 6))
    raw(s, "INSERT INTO b FORMAT JSONEachRow", f"Content-Length: {len(rows)}\r\n", half)
    time.sleep(1)
    r.check("B: rows after a body cut short of its Content-Length (5 of 10 rows sent)", 0, count("b"))

    chunk = b"%x\r\n" % len(half) + half + b"\r\n"     # one complete chunk, then the connection closes without "0\r\n\r\n"
    raw(s, "INSERT INTO b FORMAT JSONEachRow", "Transfer-Encoding: chunked\r\n", chunk)
    time.sleep(1)
    r.check("C: rows after a chunked body that ends at a row boundary without the final chunk", 0, count("b"))
    raw(s, "INSERT INTO b FORMAT JSONEachRow", "Transfer-Encoding: chunked\r\n", chunk, settings="async_insert=0&wait_end_of_query=1")
    time.sleep(1)
    r.check("D: the same with wait_end_of_query=1", 0, count("b"))
    r.note("the server's log lines about the cut bodies", s.exec("grep -c -E 'Unexpected EOF|CANNOT_READ_ALL_DATA|incomplete|Connection reset' /var/log/clickhouse-server/clickhouse-server.err.log || true"))
r.done()
