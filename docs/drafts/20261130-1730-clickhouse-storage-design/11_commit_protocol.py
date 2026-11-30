#!/usr/bin/env python3
"""Prototype of the recommended commit protocol, and its critical step under SIGKILL of the server.

Not production code. One table `control` holds every version of every control row and one header row per unit of work.
A unit of work reads at a snapshot H (rows with seq <= H) and commits by ONE synchronous INSERT of one block: its header
(seq = slot k, prev = H) and its row versions (seq = k), under the deduplication token "slot-<k>", which the server
treats as put-if-absent (experiment 08). The server refuses the block when the writer has not registered since the
server started (`registered`), read its snapshot too long ago (`not_stale`) or relies on a lease that has ended
(`lease`). After the INSERT the writer reads slot k back: its own commit id (committed), another one (the slot was
taken: conflict), or nothing (the slot's token is used up without a block: it takes the next slot). An INSERT whose
outcome is unknown is repeated unchanged. A writer registers under a fresh session id every time and never registers
an id twice, so an id is known to exactly one incarnation of the server. When a repeat is refused `registered`, the
server restarted: no attempt of the unit can land any more (those sent to the old server died with it, those sent to
the new one carry an id it will never know), and the slot is read once. When a repeat is refused for another reason,
an earlier attempt may still land in this incarnation: the slot is closed with a void header before the unit is
reported as not committed.

The experiment: WRITERS writers that do not know of each other move amounts between ACCOUNTS accounts (two row
versions and one journal row per unit), a reader sums the balances at its snapshot, and the server is killed with
SIGKILL at random moments KILLS times. Expected: every reader sees the constant total; after every restart and at the
end, every unit reported committed is there, none reported not committed is, each slot holds one commit, the headers
form one chain, and replaying the journal rows gives the balances.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/11_commit_protocol.py [kills]
"""
import json, random, statistics, sys, threading, time, uuid
import chlab

KILLS = int(sys.argv[1]) if len(sys.argv) > 1 else 6
WRITERS, ACCOUNTS, START, BOUND = 2, 10, 1000, 5
FOREVER = "2299-12-31 00:00:00.000"
DDL = f"""
CREATE TABLE incarnation(session String, ok UInt8) ENGINE=Join(ANY, LEFT, session) SETTINGS persistent=0;
CREATE TABLE control(
  seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
  CONSTRAINT registered CHECK joinGet('default.incarnation', 'ok', writer) = 1,
  CONSTRAINT not_stale CHECK issued_at >= now64(3) - INTERVAL {BOUND} SECOND,
  CONSTRAINT lease CHECK valid_until >= now64(3))
ENGINE=MergeTree ORDER BY (kind, key, seq)
SETTINGS non_replicated_deduplication_window=100000, fsync_after_insert=1, fsync_part_directory=1
"""
INSERT = dict(async_insert=0, insert_deduplicate=1, max_execution_time=20, max_threads=1, max_insert_threads=1)

class Refused(Exception):
    def __init__(self, constraint): super().__init__(constraint); self.constraint = constraint

class Writer:
    """One process of a service: it shares nothing with the other writers but the table."""
    def __init__(self, s, name):
        self.s, self.name, self.session = s, name, None
        self.stats = dict(committed=0, conflict=0, not_committed=0, unknown=0, burnt=0, void=0, reregistered=0)
        self.latency, self.log = [], []          # log: (commit_id, 'committed'|'absent', slot)

    def register(self):
        """A fresh session id, used in blocks only once this statement was acknowledged and never registered again:
        an id is known to exactly one incarnation of the server. A registration whose outcome is unknown is
        abandoned with its id."""
        while True:
            session = f"{self.name}-{uuid.uuid4().hex[:8]}"
            try:
                self.s.q(f"INSERT INTO incarnation VALUES ('{session}', 1)", timeout=3)
                self.session = session
                return
            except Exception:  # noqa: BLE001 - not acknowledged: this id is never used
                self._wait_server()

    def snapshot(self):
        """The head of the log and the server's clock, in one statement."""
        row = self.s.rows("SELECT ifNull((SELECT seq FROM control WHERE kind='commit' ORDER BY key DESC LIMIT 1), 0), toString(now64(3))", timeout=3)[0]
        return int(row[0]), row[1]

    def slot(self, k):
        rows = self.s.rows(f"SELECT commit_id FROM control WHERE kind='commit' AND key='{k:020d}'", timeout=3)
        if len(rows) > 1: raise AssertionError(f"slot {k} holds {len(rows)} headers")
        return rows[0][0] if rows else None

    def _insert(self, k, rows):
        body = "".join(json.dumps(r) + "\n" for r in rows)
        try:
            self.s.request("INSERT INTO control FORMAT JSONEachRow", body, timeout=3, insert_deduplication_token=f"slot-{k}", **INSERT)
        except chlab.HttpError as e:
            if e.headers.get("X-ClickHouse-Exception-Code") == "469":
                raise Refused(e.body.split("Constraint `")[1].split("`")[0]) from None
            raise

    def _header(self, k, h, cid, stamp, valid_until, void=0):
        return dict(seq=k, kind="commit", key=f"{k:020d}", deleted=0, body="", commit_id=cid, prev=h, void=void, writer=self.session, issued_at=stamp, valid_until=valid_until)

    def _wait_server(self):
        while True:
            try:
                self.s.q("SELECT 1", timeout=2); return
            except Exception:  # noqa: BLE001 - the server is down or restarting
                time.sleep(0.1)

    def commit(self, h, stamp, changes, valid_until=FOREVER):
        """Commits the unit read at snapshot h. Returns ('committed', k) | ('conflict', k) | ('not-committed', reason)."""
        cid, k, in_doubt = uuid.uuid4().hex, h + 1, False
        t0 = time.perf_counter()
        def done(result, slot):
            self.log.append((cid, "committed" if result == "committed" else "absent", slot))
            self.stats[{"committed": "committed", "conflict": "conflict"}.get(result, "not_committed")] += 1
            if result == "committed" and not in_doubt: self.latency.append((time.perf_counter() - t0) * 1000)
            return result, slot
        while True:
            rows = [self._header(k, h, cid, stamp, valid_until)] + [dict(seq=k, kind=c[0], key=c[1], deleted=0, body=c[2], commit_id=cid, prev=h, void=0, writer=self.session, issued_at=stamp, valid_until=valid_until) for c in changes]
            try:
                self._insert(k, rows)
                who = self.slot(k)
                if who == cid: return done("committed", k)
                if who is None: self.stats["burnt"] += 1; k += 1; continue        # the token is used up, no block: next slot
                return done("conflict", k)                                          # another writer holds the slot
            except Refused as r:
                if not in_doubt:                                                    # the only attempt of this unit was refused
                    if r.constraint == "registered":
                        self.register(); self.stats["reregistered"] += 1
                        return done("not-committed", "server-restarted")
                    return done("not-committed", r.constraint)
                return done(*self._close(k, h, cid, r.constraint))
            except Exception:  # noqa: BLE001 - timeout, reset, 5xx: the outcome of this INSERT is unknown
                in_doubt = True; self.stats["unknown"] += 1
                self._wait_server()
                # repeat the same block under the same token: at most one of the attempts lands

    def _close(self, k, h, cid, why):
        """The unit was in doubt and a repeat of its block was refused. Decide slot k for good before answering."""
        while True:
            try:
                if why == "registered":
                    # The id the unit's blocks carry is unknown to this incarnation and will stay so: none of them can
                    # land here, and those sent to the incarnation that knew it died with it. One read decides.
                    self.register(); self.stats["reregistered"] += 1
                    return ("committed", k) if self.slot(k) == cid else ("not-committed", "server-restarted")
                # Refused by an incarnation that may know the id: an earlier attempt may still land in it. Close the
                # slot under the same id; if the server does not know the id after all, the refusal says so.
                who = self.slot(k)
                if who == cid: return "committed", k
                if who is not None: return "not-committed", why
                _, stamp = self.snapshot()
                self._insert(k, [self._header(k, h, cid + "/void", stamp, FOREVER, void=1)])
                who = self.slot(k)
                if who == cid: return "committed", k
                if who == cid + "/void": self.stats["void"] += 1
                elif who is None: self.stats["burnt"] += 1      # the token is used up without a block: nothing lands in this slot
                return "not-committed", why
            except Refused as r:
                why = r.constraint
            except Exception:  # noqa: BLE001
                self._wait_server()

def balances(s, h):
    return {int(k): int(v) for k, v in s.rows(f"SELECT key, argMax(body, seq) FROM control WHERE kind='acct' AND seq <= {h} GROUP BY key", timeout=5)}

def transfer_loop(w, stop, seed):
    rnd = random.Random(seed)
    while not stop.is_set():
        try:
            h, stamp = w.snapshot()
            bal = balances(w.s, h)
            a, b = rnd.sample(range(ACCOUNTS), 2); amount = rnd.randint(1, 50)
            if bal[a] < amount: continue
            w.commit(h, stamp, [("acct", str(a), str(bal[a] - amount)), ("acct", str(b), str(bal[b] + amount)), ("xfer", f"{h + 1:020d}", json.dumps([a, b, amount]))])
        except (Refused, AssertionError):
            raise
        except Exception:  # noqa: BLE001 - a read failed because the server is down
            time.sleep(0.05)

def reader_loop(s, stop, seen):
    while not stop.is_set():
        try:
            h = int(s.one("SELECT ifNull((SELECT seq FROM control WHERE kind='commit' ORDER BY key DESC LIMIT 1), 0)", timeout=3))
            total = int(s.one(f"SELECT sum(toInt64(b)) FROM (SELECT argMax(body, seq) AS b FROM control WHERE kind='acct' AND seq <= {h} GROUP BY key)", timeout=5))
            seen.append(total)
        except Exception:  # noqa: BLE001
            time.sleep(0.05)

def audit(r, s, writers, label):
    heads = s.rows("SELECT seq, prev, commit_id, void FROM control WHERE kind='commit' ORDER BY seq")
    seqs = [int(x[0]) for x in heads]
    r.check(f"{label}: slots that hold more than one header", 0, len(seqs) - len(set(seqs)))
    chain, last = True, 0
    for seq, prev, _, _ in heads:
        chain &= int(prev) == last; last = int(seq)
    r.check(f"{label}: the headers form one chain (each names the header before it)", True, chain)
    present = {x[2] for x in heads}
    logs = [e for w in writers for e in list(w.log)]
    r.check(f"{label}: units reported committed that are missing", 0, sum(1 for cid, out, _ in logs if out == "committed" and cid not in present))
    r.check(f"{label}: units reported not committed (or conflict) that are present", 0, sum(1 for cid, out, _ in logs if out == "absent" and cid in present))
    h = last
    bal = balances(s, h)
    r.check(f"{label}: total of the balances at the head", ACCOUNTS * START, sum(bal.values()))
    replay = {i: START for i in range(ACCOUNTS)}
    for (body,) in s.rows(f"SELECT body FROM control WHERE kind='xfer' AND seq <= {h} ORDER BY seq"):
        a, b, amount = json.loads(body); replay[a] -= amount; replay[b] += amount
    r.check(f"{label}: replaying the journal rows gives the balances", True, replay == bal)
    live = sum(1 for x in heads if int(x[3]) == 0) - 1      # minus the initial commit
    r.check(f"{label}: journal rows = commits that are not void", live, int(s.one("SELECT count() FROM control WHERE kind='xfer'")))
    return h

r = chlab.Report(f"11 commit protocol under SIGKILL: {WRITERS} writers, {KILLS} kills")
with chlab.server("protocol") as s:
    r.note("server", s.version())
    s.multi(DDL)
    writers = [Writer(s, f"w{i}") for i in range(WRITERS)]
    for w in writers: w.register()
    h, stamp = writers[0].snapshot()
    r.check("initial commit", ("committed", 1), writers[0].commit(h, stamp, [("acct", str(i), str(START)) for i in range(ACCOUNTS)]))
    writers[0].log.clear(); writers[0].latency.clear()

    stop, seen = threading.Event(), []
    threads = [threading.Thread(target=transfer_loop, args=(w, stop, i)) for i, w in enumerate(writers)] + [threading.Thread(target=reader_loop, args=(s, stop, seen))]
    [t.start() for t in threads]
    rnd = random.Random(11)
    for kill in range(KILLS):
        time.sleep(rnd.uniform(2.0, 4.0))
        s.kill9(); time.sleep(rnd.uniform(0.0, 1.0)); s.restart_after_kill()
    time.sleep(3.0)
    stop.set(); [t.join() for t in threads]
    head = audit(r, s, writers, "after the last restart, writers stopped")
    r.check("totals the reader saw at its snapshots, while writers ran and the server was killed", {ACCOUNTS * START}, set(seen))
    r.note("snapshots the reader summed", len(seen))
    for w in writers:
        r.note(f"writer {w.session}", w.stats)
    lat = [x for w in writers for x in w.latency]
    if lat:
        r.note("commit (INSERT with fsync + read-back of the slot), ms p50 / p95 / p99", "%.1f / %.1f / %.1f" % (statistics.median(lat), sorted(lat)[int(len(lat) * .95)], sorted(lat)[int(len(lat) * .99)]))
    r.note("head of the log, headers, void headers", (head, int(s.one("SELECT count() FROM control WHERE kind='commit'")), int(s.one("SELECT count() FROM control WHERE kind='commit' AND void"))))

    # A writer that read its snapshot longer ago than the bound is refused by the server itself.
    z = writers[0]; h, stamp = z.snapshot(); time.sleep(BOUND + 1.5)
    r.check("a unit whose snapshot is older than the bound", ("not-committed", "not_stale"), z.commit(h, stamp, [("acct", "0", "0")]))
    # A unit that relies on a lease that has ended is refused by the server itself.
    h, stamp = z.snapshot()
    r.check("a unit that relies on a lease that has ended", ("not-committed", "lease"), z.commit(h, stamp, [("acct", "0", "0")], valid_until="2020-01-01 00:00:00.000"))
    # A writer that never registered with this incarnation of the server is refused; here it then registers and, the slot being empty, reports the unit as not committed.
    n = Writer(s, "unregistered"); n.session = "unregistered-never"; h, stamp = n.snapshot()
    r.check("a unit of a writer that has not registered since the server started", ("not-committed", "server-restarted"), n.commit(h, stamp, [("acct", "0", "0")]))
    audit(r, s, writers + [n], "after the refused units")

    # The branches the random kills seldom or never reach, each forced once on a live server.
    class Faulty(Writer):
        """The first INSERT of the next commit fails on the client: after the server took it (`landed`) or before it
        left (`lost`); the wait before the repeat takes `pause` seconds."""
        def __init__(self, s, name): super().__init__(s, name); self.fault, self.pause = None, 0.0
        def _insert(self, k, rows):
            fault, self.fault = self.fault, None
            if fault == "landed": super()._insert(k, rows)
            if fault: raise TimeoutError("injected")
            super()._insert(k, rows)
        def _wait_server(self):
            time.sleep(self.pause); super()._wait_server()
    f = Faulty(s, "faulty"); f.register()
    soon = lambda: s.one("SELECT toString(now64(3) + INTERVAL 1 SECOND)")
    change = lambda: [("xfer", f"{f.snapshot()[0] + 1:020d}", json.dumps([0, 0, 0]))]

    h, stamp = f.snapshot(); f.fault = "landed"
    r.check("INSERT taken by the server, answer lost, repeated unchanged", ("committed", h + 1), f.commit(h, stamp, change()))
    r.check("  its rows are there once (the repeat was dropped by the token)", 2, int(s.one(f"SELECT count() FROM control WHERE seq = {h + 1}")))

    h, stamp = f.snapshot(); f.fault, f.pause = "landed", 1.6
    r.check("INSERT taken by the server, answer lost, the repeat refused because the lease ended meanwhile", ("committed", h + 1), f.commit(h, stamp, change(), valid_until=soon()))

    h, stamp = f.snapshot(); f.fault, f.pause = "lost", 1.6
    r.check("INSERT lost before the server, the repeat refused because the lease ended: the slot is closed by a void header", ("not-committed", "lease"), f.commit(h, stamp, change(), valid_until=soon()))
    r.check("  the slot holds the void header and nothing else", [[1, 1]], s.rows(f"SELECT void, count() FROM control WHERE seq = {h + 1} GROUP BY void"))
    f.pause = 0.0
    h2, stamp = f.snapshot()
    r.check("  the next unit continues after the void slot", ("committed", h + 2), f.commit(h2, stamp, change()))

    # A token used up without a block (what a server killed between the token's record and the part would leave):
    # made here by a block under the token whose rows are then deleted.
    h, stamp = f.snapshot()
    s.request("INSERT INTO control FORMAT JSONEachRow", json.dumps(f._header(h + 1, h, "burnt", stamp, FOREVER)) + "\n", insert_deduplication_token=f"slot-{h + 1}", **INSERT)
    s.q(f"DELETE FROM control WHERE seq = {h + 1}")
    burnt = f.stats["burnt"]
    r.check("a slot whose token is used up without a block: the unit takes the next slot", ("committed", h + 2), f.commit(h, stamp, change()))
    r.check("  slots found used up", 1, f.stats["burnt"] - burnt)

    # An attempt that reaches the restarted server and is evaluated only after the writer registered again (the body of
    # the INSERT arrives late; a server still loading tables delays it the same way). First the rule this prototype had
    # before the review, which registered the SAME id again and read the slot once: the unit it reports as not
    # committed is then applied. Then the rule above.
    import socket, urllib.parse
    class Delayed:
        """An INSERT whose last bytes are held back: the server evaluates its block only after `finish`."""
        def __init__(self, s, k, rows):
            body = "".join(json.dumps(x) + "\n" for x in rows).encode()
            params = urllib.parse.urlencode({"query": "INSERT INTO control FORMAT JSONEachRow", "insert_deduplication_token": f"slot-{k}", **{a: str(b) for a, b in INSERT.items()}})
            head = f"POST /?{params} HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Length: {len(body)}\r\n" + "".join(f"{a}: {b}\r\n" for a, b in s.headers().items()) + "\r\n"
            self.c = socket.create_connection(("127.0.0.1", s.port), timeout=30)
            self.c.sendall(head.encode() + body[:-20]); self.rest = body[-20:]
        def finish(self):
            self.c.sendall(self.rest); data = b""
            while True:
                part = self.c.recv(65536)
                if not part: break
                data += part
            self.c.close(); text = data.decode("utf-8", "replace")
            return "landed" if text.startswith("HTTP/1.1 200") else (text.split("Constraint `")[1].split("`")[0] if "Constraint `" in text else text[:80])
    class Late(Faulty):
        """The first INSERT of the next commit is held back in the server and its outcome is unknown to the writer."""
        def _insert(self, k, rows):
            if self.fault == "held":
                self.fault = None; self.held = Delayed(self.s, k, rows); raise TimeoutError("injected")
            super()._insert(k, rows)
    class SameIdAgain(Late):
        """The rule before the review: after a restart, register the same session id again."""
        def register(self):
            self.session = self.session or f"{self.name}-{uuid.uuid4().hex[:8]}"
            self.s.q(f"INSERT INTO incarnation VALUES ('{self.session}', 1)", timeout=3)
    for cls, label, landed, present in ((SameIdAgain, "the earlier rule (same id registered again)", "landed", True), (Late, "a fresh id for every registration", "registered", False)):
        w = cls(s, "late"); w.register()
        s.kill9(); s.restart_after_kill()
        h, stamp = w.snapshot(); w.fault = "held"
        before = len(w.log)
        r.check(f"{label}: what the writer reports for a unit whose first INSERT is held back in the restarted server", ("not-committed", "server-restarted"), w.commit(h, stamp, [("xfer", f"{h + 1:020d}", json.dumps([0, 0, 0]))]))
        r.check(f"{label}: what the held INSERT gets once its body is complete", landed, w.held.finish())
        cid = w.log[before][0]
        r.check(f"{label}: the unit reported as not committed is in the table", present, int(s.one(f"SELECT count() FROM control WHERE commit_id = '{cid}'")) > 0)
        if present: w.log[before] = (cid, "committed", h + 1)       # the audit below counts what is true, not what the earlier rule reported
        writers.append(w)
    for w in [f, n] + writers: w.register()                          # the server restarted twice: every writer of the audit registers afresh
    audit(r, s, writers + [n, f], "after the forced branches")
r.done()
