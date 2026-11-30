#!/usr/bin/env python3
"""Question: is an INSERT with a deduplication token a put-if-absent among concurrent writers of a non-replicated
MergeTree table, and can the server itself refuse a stale writer's block?

Steps: (A) WRITERS threads race to insert a different block under the same token, for SLOTS tokens: exactly one block
per token must land, and every writer, winner or loser, must see that block at its next read; what the HTTP answer
tells the losers; (B) the block number of a row survives a merge when
enable_block_number_column=1, and orders the slots; (C) a CHECK constraint with now64() refuses a block stamped too
long ago; (D) a CHECK constraint over a non-persistent Join table refuses every writer that has not registered since
the server started.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/08_put_if_absent.py
"""
import json, threading
import chlab

WRITERS, SLOTS = 8, 300
r = chlab.Report("08 deduplication token as put-if-absent; server-side refusals of stale blocks")
with chlab.server("cas") as s:
    r.note("server", s.version())
    s.q("""CREATE TABLE log(seq UInt64, commit_id String, writer UInt32, n UInt8) ENGINE=MergeTree ORDER BY (seq, n)
           SETTINGS non_replicated_deduplication_window=100000, enable_block_number_column=1""")
    summaries, barrier, unseen = {}, threading.Barrier(WRITERS), []
    def writer(w):
        for k in range(1, SLOTS + 1):
            body = "".join(json.dumps({"seq": k, "commit_id": f"w{w}-k{k}", "writer": w, "n": n}) + "\n" for n in range(3))
            barrier.wait()
            _, h, _ = s.request("INSERT INTO log FORMAT JSONEachRow", body, async_insert=0, insert_deduplication_token=f"seq-{k}")
            summaries[(w, k)] = h.get("X-ClickHouse-Summary", "")
            # What the commit protocol relies on: once an INSERT under a token was answered, the block that holds the
            # slot (this writer's or the winner's) is visible to this writer's next read.
            if int(s.one(f"SELECT uniqExact(commit_id) FROM log WHERE seq = {k}")) != 1:
                unseen.append((w, k))
    ts = [threading.Thread(target=writer, args=(w,)) for w in range(WRITERS)]
    [t.start() for t in ts]; [t.join() for t in ts]
    per = s.rows("SELECT seq, uniqExact(commit_id), count() FROM log GROUP BY seq ORDER BY seq")
    r.check(f"A: slots with exactly one block of 3 rows, of {SLOTS} raced by {WRITERS} writers", SLOTS, sum(1 for p in per if int(p[1]) == 1 and int(p[2]) == 3))
    r.check("A: slots present", SLOTS, len(per))
    r.check(f"A: read-backs right after an answered INSERT that did not see exactly one block in the slot, of {WRITERS * SLOTS} (winners and losers)", [], unseen)
    r.note("A: winners per writer", s.rows("SELECT writer, uniqExact(seq) FROM log GROUP BY writer ORDER BY writer"))
    win = s.one("SELECT writer FROM log WHERE seq=1 LIMIT 1")
    lose = [w for w in range(WRITERS) if str(w) != str(win)][0]
    r.note("A: X-ClickHouse-Summary of the winner and of a loser of slot 1", (summaries[(int(win), 1)], summaries[(lose, 1)]))
    r.note("A: server profile event DuplicatedInsertedBlocks", s.one("SELECT value FROM system.events WHERE event='DuplicatedInsertedBlocks'"))

    before = s.rows("SELECT seq, n, _block_number FROM log ORDER BY seq, n")
    s.q("OPTIMIZE TABLE log FINAL")
    after = s.rows("SELECT seq, n, _block_number FROM log ORDER BY seq, n")
    r.check("B: active parts after OPTIMIZE FINAL", 1, int(s.one("SELECT count() FROM system.parts WHERE table='log' AND active")))
    r.check("B: _block_number of every row is the same before and after the merge", True, before == after)
    blocks = [int(x[2]) for x in after if int(x[1]) == 0]
    r.check("B: block numbers grow with the slot (slot k was raced only after slot k-1 was acknowledged)", True, blocks == sorted(blocks) and len(set(blocks)) == SLOTS)

    s.q("""CREATE TABLE fresh(seq UInt64, issued_at DateTime64(3), CONSTRAINT not_stale CHECK issued_at >= now64(3) - INTERVAL 5 SECOND)
           ENGINE=MergeTree ORDER BY seq""")
    s.q("INSERT INTO fresh SELECT 1, now64(3)", async_insert=0)
    try:
        s.q("INSERT INTO fresh SELECT 2, now64(3) - INTERVAL 10 SECOND", async_insert=0); refused = "accepted"
    except chlab.HttpError as e:
        refused = f"HTTP {e.status} code {e.headers.get('X-ClickHouse-Exception-Code')}"
    r.check("C: a block stamped 10 s ago against a 5 s bound", "HTTP 500 code 469", refused)
    r.check("C: rows", 1, int(s.one("SELECT count() FROM fresh")))

    s.multi("""CREATE TABLE incarnation(session String, ok UInt8) ENGINE=Join(ANY, LEFT, session) SETTINGS persistent=0;
               CREATE TABLE fenced(seq UInt64, session String, CONSTRAINT registered CHECK joinGet('default.incarnation','ok',session)=1) ENGINE=MergeTree ORDER BY seq""")
    def put(seq):
        try:
            s.q(f"INSERT INTO fenced VALUES ({seq},'writer-a')", async_insert=0); return "accepted"
        except chlab.HttpError as e:
            return f"HTTP {e.status} code {e.headers.get('X-ClickHouse-Exception-Code')}"
    r.check("D: before the writer registered", "HTTP 500 code 469", put(1))
    s.q("INSERT INTO incarnation VALUES ('writer-a',1)")
    r.check("D: after it registered", "accepted", put(2))
    s.kill9(); s.restart_after_kill()
    r.check("D: after SIGKILL and restart of the server (the registration is gone)", "HTTP 500 code 469", put(3))
    s.q("INSERT INTO incarnation VALUES ('writer-a',1)")
    r.check("D: after registering again", "accepted", put(4))
    r.check("D: rows", [[2], [4]], s.rows("SELECT seq FROM fenced ORDER BY seq"))
r.done()
