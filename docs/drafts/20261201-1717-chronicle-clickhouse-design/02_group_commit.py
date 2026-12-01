#!/usr/bin/env python3
"""Experiment 02: several queued units in one block (group commit), with real blocks of the engine's protocol.

A committer (one thread, one kept connection, one registered session id) takes the units that wait, up to a bound,
opens once (head and clock), runs each member's work in arrival order over the state at the head and the writes of the
members before it, and sends ONE block for the slot after the head: one header and one version per key. The read-back
decides for all members. Section 3.5 of the design states the protocol; this script measures it and forces its faults.

Parts:
  A  throughput and latency, closed loop of K submitters, for bounds 1 (the engine as it is) and 64:
       `no read`       a member writes one row and reads nothing (its rows are known to the process);
       `member reads`  a member reads six rows in one statement of its own (a renewal's authority), writes one row;
       `declared`      the members' six rows each are read by ONE statement for the whole group, before the works run;
     and `pipelined`: the read-back of a block is also the opening read of the next (one statement).
  B  what one block holds: serial semantics (a counter each member increments), one version per key, one block per slot.
  C  faults: a second writer takes the slot; a member's lease ends before the block is evaluated; a member's work
     throws; the server is killed (SIGKILL) while groups commit, several times.

Usage: 02_group_commit.py [seconds per throughput cell, default 6] [kills, default 6]
"""
import json, queue, random, sys, threading, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
SECONDS = float(sys.argv[1]) if len(sys.argv) > 1 else 6.0
KILLS = int(sys.argv[2]) if len(sys.argv) > 2 else 6
USERS, JOBS, BALLAST = 200, 2000, 300000
random.seed(2)
admin = lab.Conn()
db = lab.fresh_database(admin)
print(f'server {admin.ok("default", "SELECT version()").text().strip()} database {db} load {lab.load()}')
lab.create_engine_tables(admin, db)

HEAD_SLOT = ("SELECT ifNull((SELECT seq FROM control WHERE kind = 'commit' ORDER BY key DESC LIMIT 1), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp, "
             "(SELECT groupArray(commit_id) FROM control WHERE kind = 'commit' AND key = {key:String}) AS holders FORMAT JSONEachRow")


def scan_text(count):
    keys = ', '.join(f"({{pk{i}:String}}, {{pv{i}:String}})" for i in range(count))
    return (f"SELECT kind, key, newest.1 AS body, newest.2 AS n1 FROM (SELECT kind, key, argMax((body, n1, deleted), seq) AS newest FROM control "
            f"WHERE (kind, key) IN ({keys}) AND seq <= {{head:UInt64}} AND {lab.ALIVE} GROUP BY kind, key) WHERE newest.3 = 0 FORMAT JSONEachRow")


class Refused(Exception):
    def __init__(self, constraint): super().__init__(constraint); self.constraint = constraint


class Member:
    def __init__(self, work, reads=(), lease=lab.FOREVER):
        self.work, self.reads, self.lease = work, list(reads), lease
        self.done, self.outcome, self.result, self.submitted = threading.Event(), None, None, time.perf_counter()


class View:
    """What a member's work sees: the state at the group's head, the writes of the members before it, its own."""
    def __init__(self, committer, head, stamp, overlay, prefetched):
        self.committer, self.head, self.stamp, self.overlay, self.prefetched, self.own = committer, head, stamp, overlay, prefetched, {}
        self.read_keys = set()

    def get(self, kind, key):
        self.read_keys.add((kind, key))
        for layer in (self.own, self.overlay):
            if (kind, key) in layer:
                change = layer[(kind, key)]
                return None if change.get('deleted') else change
        if (kind, key) in self.prefetched: return self.prefetched[(kind, key)]
        return self.committer.read([(kind, key)], self.head, self.stamp).get((kind, key))

    def get_many(self, keys):
        missing = [k for k in keys if k not in self.own and k not in self.overlay and k not in self.prefetched]
        found = self.committer.read(missing, self.head, self.stamp) if missing else {}
        self.prefetched.update({k: found.get(k) for k in missing})
        return {k: self.get(*k) for k in keys}

    def put(self, **change): self.own[(change['kind'], change['key'])] = change
    def delete(self, kind, key): self.own[(kind, key)] = dict(kind=kind, key=key, deleted=1)


class Committer(threading.Thread):
    def __init__(self, bound, pipelined=False, declared=False, name='engine'):
        super().__init__(daemon=True)
        self.bound, self.pipelined, self.declared = bound, pipelined, declared
        self.conn, self.queue, self.stop = lab.Conn(), queue.Queue(), False
        self.writer = lab.register(self.conn, db)
        self.groups, self.sizes, self.statements, self.next_open, self.used_up, self.lost_readbacks = 0, [], 0, None, 0, 0
        self.before_commit = None        # a hook of the fault cases: called with (head) after the works ran
        self.committed_slots = []        # (slot, commit_id, members) of the groups it reported committed
        self.absent = []                 # commit ids of the groups it reported as not committed

    def submit(self, work, reads=(), lease=lab.FOREVER):
        member = Member(work, reads, lease); self.queue.put(member); return member

    def call(self, work, reads=(), lease=lab.FOREVER):
        member = self.submit(work, reads, lease); member.done.wait(); return member

    def statement(self, *args, **kw):
        self.statements += 1
        return self.conn.run(db, *args, **kw)

    def read(self, keys, head, stamp):
        if not keys: return {}
        parameters = [('head', str(head)), ('deadline', str(stamp + 60000))]
        for index, (kind, key) in enumerate(keys): parameters += [(f'pk{index}', kind), (f'pv{index}', key)]
        answer = self.statement(scan_text(len(keys)), settings=lab.POINT, parameters=parameters)
        assert answer.acknowledged(), (answer.told(), answer.text()[:300])
        return {(r['kind'], r['key']): dict(kind=r['kind'], key=r['key'], body=r['body'], n1=int(r['n1'])) for r in answer.rows()}

    def opening(self):
        if self.pipelined and self.next_open is not None:
            opened, self.next_open = self.next_open, None
            return opened
        answer = self.statement(lab.HEAD_AND_STAMP, settings=lab.POINT)
        assert answer.acknowledged(), (answer.told(), answer.text()[:300])
        one = answer.one(); return int(one['head']), int(one['stamp'])

    def slot(self, slot):
        """The read-back, asked until the server answers it (after a restart of the server: by a writer registered anew)."""
        while True:
            try: return self.slot_once(slot)
            except lab.Lost:
                self.conn.close(); self.next_open = None; self.lost_readbacks += 1; self.reregister()

    def slot_once(self, slot):
        """Pipelined, the same statement is the next group's opening read."""
        if self.pipelined:
            one = self.statement(HEAD_SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(slot))]).one()
            self.next_open = (int(one['head']), int(one['stamp']))
            return one['holders']
        return self.statement(lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(slot))]).one()['holders']

    def run(self):
        while not self.stop:
            try: members = [self.queue.get(timeout=0.05)]
            except queue.Empty: self.next_open = None; continue
            while len(members) < self.bound:
                try: members.append(self.queue.get_nowait())
                except queue.Empty: break
            try: self.group(members)
            except Exception as error:   # noqa: BLE001 - an experiment: report and stop
                for member in members:
                    if not member.done.is_set(): member.outcome = f'fault: {error!r}'; member.done.set()
                raise

    def answer(self, members, outcome):
        for member in members: member.outcome = outcome; member.done.set()

    def group(self, members):
        while members:
            try: head, stamp = self.opening()
            except lab.Lost: return self.unavailable(members)
            overlay, live, prefetched = {}, [], {}
            if self.declared:
                keys = sorted({key for member in members for key in member.reads})
                try: prefetched = {key: None for key in keys} | self.read(keys, head, stamp)
                except lab.Lost: return self.unavailable(members)
            for member in members:
                view = View(self, head, stamp, overlay, prefetched)
                try: member.result = member.work(view)
                except lab.Lost: return self.unavailable(members)
                except Exception as error:   # noqa: BLE001 - the member's own failure: nothing of it enters the block
                    member.outcome = f'work failed: {error}'; member.done.set(); continue
                if member.lease < stamp: member.outcome = 'lease-ended'; member.done.set(); continue
                member.view = view; overlay.update(view.own); live.append(member)
            if not live: return
            if not overlay: return self.answer(live, 'committed (no write)')
            if self.before_commit: self.before_commit(head)
            members = self.commit(head, stamp, overlay, live)   # the members to run again in a later group, if any

    def unavailable(self, members):
        self.conn.close(); self.next_open = None; self.reregister()
        self.answer([m for m in members if not m.done.is_set()], 'store-unavailable')

    def reregister(self):
        """After the server restarted: a fresh session id, never the old one again (5.2)."""
        deadline = time.time() + 120
        while time.time() < deadline:
            try: self.writer = lab.register(self.conn, db); return
            except (lab.Lost, AssertionError): time.sleep(0.2)
        raise RuntimeError('the server did not come back')

    def commit(self, head, stamp, overlay, live):
        slot, commit_id = head + 1, uuid.uuid4().hex
        valid_until = min(member.lease for member in live)
        changes = [dict(change) for change in overlay.values()]
        in_doubt = False
        while True:
            body = lab.block(slot, head, commit_id, self.writer, stamp, valid_until, changes)
            # the header's body: how many members the block holds (an aid of the audit, 3.5)
            first, rest = body.split(b'\n', 1); header = json.loads(first); header['body'] = str(len(live)); body = lab.lines([header]) + rest
            try:
                answer = self.statement(lab.COMMIT, lab.commit_settings(slot), rows=body)
            except lab.Lost:
                in_doubt = True; self.conn.close(); time.sleep(0.2); continue
            if answer.acknowledged():
                holders = self.slot(slot)
                if holders == [commit_id]: return self.resolved(slot, commit_id, live, True, None)
                if holders: self.next_open = None; return self.resolved(slot, commit_id, live, False, 'conflict-with-writer')
                self.used_up += 1; slot += 1; self.next_open = None; continue    # the token is used up: the next slot, the same prev (5.2 step 4)
            constraint = next((name for name in ('registered', 'not_stale', 'lease') if f'Constraint `{name}`' in answer.text()), None)
            if answer.exception() == '469' and constraint == 'registered':
                # the restart exit: no attempt of this group can land any more; a fresh id, one read of the slot
                self.reregister()
                holders = self.statement(lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(slot))]).one()['holders']
                self.next_open = None
                return self.resolved(slot, commit_id, live, holders == [commit_id], 'store-unavailable')
            if answer.exception() == '469' and constraint == 'lease' and not in_doubt:
                # the only attempt was refused: nothing of the block exists. The members whose lease ended are told so;
                # the others run again in the next group (nothing of this one exists, and each work is run against the
                # state it then finds)
                now = lab.now(self.conn, db); self.statements += 1; self.next_open = None
                ended = [m for m in live if m.lease < now]
                self.answer(ended, 'lease-ended')
                self.absent.append(commit_id)
                return [m for m in live if m.lease >= now]
            if not in_doubt and answer.exception() == '469':
                self.absent.append(commit_id); self.answer(live, f'refused: {constraint}'); return []
            in_doubt = True; time.sleep(0.2)       # any other answer leaves the attempt in doubt: the same block again

    def resolved(self, slot, commit_id, live, committed, otherwise):
        if committed:
            self.groups += 1; self.sizes.append(len(live)); self.committed_slots.append((slot, commit_id, len(live)))
            self.answer(live, 'committed')
        else:
            self.absent.append(commit_id); self.answer(live, otherwise)
        return []


# -- fill: users, targets, preferences, sources, revisions, jobs and ballast --------------------------------------------
stamp = lab.now(admin, db)
filler = lab.register(admin, db)
users = [f'user-{u:04d}' for u in range(USERS)]
jobs, changes = [], []
for user in users:
    changes += [dict(kind='user', key=user, body='{"enabled":true}'), dict(kind='target', key=user, body='{"profile":"p1"}', n1=3), dict(kind='pref', key=user, body='{"on":true}', n1=1)]
for index in range(JOBS):
    job, source, owner = f'job-{index:05d}', f'source-{index:05d}', users[index % USERS]
    jobs.append((job, source, owner))
    changes += [dict(kind='job', key=job, body='{"state":"Running"}' + 'j' * 200, n1=1), dict(kind='src', key=source, body='{"head":2}', n1=2), dict(kind='rev', key=f'{source}/0000000002', body='r' * 300, n1=80)]
changes += [dict(kind='ckpt', key=f'ballast-{index:07d}', body='stage-x', s1='h' * 64) for index in range(BALLAST)]
slot = 0
while changes:
    part, changes = changes[:100000], changes[100000:]
    slot += 1; lab.bulk(admin, db, filler, slot, slot - 1, stamp, part)
admin.ok(db, 'OPTIMIZE TABLE control FINAL', seconds=300)
print(f'filled: {admin.ok(db, "SELECT count() AS n FROM control FORMAT JSONEachRow").one()["n"]} rows of control')


def authority_keys(index):
    job, source, owner = jobs[index % JOBS]
    return [('job', job), ('src', source), ('rev', f'{source}/0000000002'), ('user', owner), ('target', owner), ('pref', owner)]


def renewal(index, declared):
    keys = authority_keys(index)
    def work(view):
        found = view.get_many(keys)
        assert all(found[key] is not None for key in keys), found
        view.put(kind='job', key=keys[0][1], body='{"state":"Running"}' + 'j' * 200, n1=found[keys[0]]['n1'] + 1)
    return work, (keys if declared else ())


def report(index):
    def work(view): view.put(kind='collector', key=f'user-{index % USERS:04d}/collector-{index % 1000:04d}', body='x' * 600, n1=index)
    return work, ()


def audit(label, committers):
    """One header per slot, one block per slot, every reported group whole and every refused one absent."""
    doubles = admin.ok(db, "SELECT count() AS n FROM (SELECT key FROM control WHERE kind = 'commit' GROUP BY key HAVING count() > 1) FORMAT JSONEachRow").one()['n']
    blocks = admin.ok(db, "SELECT count() AS n FROM (SELECT seq FROM control GROUP BY seq HAVING uniqExact(_block_number) > 1) FORMAT JSONEachRow").one()['n']
    chain = admin.ok(db, "SELECT count() AS n FROM (SELECT seq, prev, lagInFrame(seq) OVER (ORDER BY seq) AS before FROM control WHERE kind = 'commit') WHERE before != 0 AND prev != before FORMAT JSONEachRow").one()['n']
    versions = admin.ok(db, "SELECT count() AS n FROM (SELECT kind, key, seq FROM control GROUP BY kind, key, seq HAVING count() > 1) FORMAT JSONEachRow").one()['n']
    present = {row['commit_id']: (int(row['seq']), row['body']) for row in admin.ok(db, "SELECT commit_id, seq, body FROM control WHERE kind = 'commit' FORMAT JSONEachRow").rows()}
    reported = sum(len(c.committed_slots) for c in committers)
    missing = sum(1 for c in committers for slot_, commit_id, size in c.committed_slots if present.get(commit_id) != (slot_, str(size)))
    landed = sum(1 for c in committers for commit_id in c.absent if commit_id in present)
    print(f'  audit {label}: slots with two headers {doubles}, slots of more than one block {blocks}, breaks of the chain {chain}, keys with two versions in a slot {versions}, '
          f'groups reported committed {reported} of which missing {missing}, groups reported absent {sum(len(c.absent) for c in committers)} of which present {landed}')
    assert (int(doubles), int(blocks), int(chain), int(versions), missing, landed) == (0, 0, 0, 0, 0, 0)


# -- A: throughput ---------------------------------------------------------------------------------------------------
def closed_loop(committer, make, submitters, seconds):
    latencies, lock, stop = [], threading.Lock(), time.perf_counter() + seconds
    def submitter(number):
        index = number * 1000003
        while time.perf_counter() < stop:
            index += 1
            work, reads = make(index)
            start = time.perf_counter(); member = committer.call(work, reads)
            assert member.outcome == 'committed', member.outcome
            with lock: latencies.append((time.perf_counter() - start) * 1000)
    threads = [threading.Thread(target=submitter, args=(n,)) for n in range(submitters)]
    started = time.perf_counter()
    for t in threads: t.start()
    for t in threads: t.join()
    return latencies, time.perf_counter() - started

print(f'\nA. closed loop, {SECONDS:.0f} s a cell; load {lab.load()}')
print('| unit | reads | bound | read-back | submitters | units per second | members per block | statements per unit | latency p50 / p99 ms |')
print('|---|---|---|---|---|---|---|---|---|')
all_committers = []
CELLS = [('report (1 row)', 'no read', lambda i: report(i), False), ('renewal (6 rows read, 1 row)', 'member reads', lambda i: renewal(i, False), False),
         ('renewal (6 rows read, 1 row)', 'declared', lambda i: renewal(i, True), True)]
for unit, reads, make, declared in CELLS:
    for bound, pipelined in ((1, False), (64, False), (64, True)):
        if bound == 1 and declared: continue
        for submitters in (1, 4, 16, 64):
            committer = Committer(bound, pipelined, declared); committer.start(); all_committers.append(committer)
            latencies, elapsed = closed_loop(committer, make, submitters, SECONDS)
            committer.stop = True; committer.join()
            p50, p90, p99, mean = lab.quantiles(latencies)
            print(f'| {unit} | {reads} | {bound} | {"is the next opening read" if pipelined else "its own statement"} | {submitters} | {len(latencies) / elapsed:.0f} | '
                  f'{len(latencies) / max(1, committer.groups):.1f} | {committer.statements / len(latencies):.2f} | {p50:.0f} / {p99:.0f} |', flush=True)
audit('after A', all_committers)

# -- D: what a short unit waits for beside a busy queue ----------------------------------------------------------------
print(f'\nD. a renewal every 100 ms beside 16 submitters of units that read (a renewal\'s shape, member reads); {SECONDS:.0f} s a row; load {lab.load()}')
print('| bound | reads of the others | renewal latency p50 / p90 / p99 ms | renewals | others per second |')
print('|---|---|---|---|---|')
for bound, declared in ((1, False), (64, False), (64, True)):
    committer = Committer(bound, False, declared); committer.start(); all_committers.append(committer)
    probe, stop_probe = [], [False]
    def prober():
        index = 0
        while not stop_probe[0]:
            index += 1
            work, reads = renewal(JOBS - 1 - (index % 50), declared)
            start = time.perf_counter(); member = committer.call(work, reads)
            assert member.outcome == 'committed', member.outcome
            probe.append((time.perf_counter() - start) * 1000); time.sleep(0.1)
    thread = threading.Thread(target=prober); thread.start()
    latencies, elapsed = closed_loop(committer, lambda i: renewal(i % (JOBS - 100), declared), 16, SECONDS)
    stop_probe[0] = True; thread.join(); committer.stop = True; committer.join()
    p50, p90, p99, mean = lab.quantiles(probe)
    print(f'| {bound} | {"declared" if declared else "member reads"} | {p50:.0f} / {p90:.0f} / {p99:.0f} | {len(probe)} | {len(latencies) / elapsed:.0f} |', flush=True)
audit('after D', all_committers)

# -- B: what one block holds -------------------------------------------------------------------------------------------
print(f'\nB. serial semantics inside a block; load {lab.load()}')
committer = Committer(64); committer.start(); all_committers.append(committer)
def increment(view):
    current = view.get('counter', 'c'); value = (current['n1'] if current else 0) + 1
    view.put(kind='counter', key='c', body='', n1=value); return value
members = [committer.submit(increment) for _ in range(500)]
for member in members: member.done.wait()
results = sorted(member.result for member in members)
state = admin.ok(db, "SELECT argMax(n1, seq) AS n, count() AS versions FROM control WHERE kind = 'counter' AND key = 'c' FORMAT JSONEachRow").one()
print(f'  500 increments of one counter submitted at once: answers 1..500 each once: {results == list(range(1, 501))}; the counter is {state["n"]}; '
      f'versions of the counter in the log {state["versions"]} (one for each block: {committer.groups} blocks, sizes {min(committer.sizes)} to {max(committer.sizes)})')
assert results == list(range(1, 501)) and int(state['n']) == 500 and int(state['versions']) == committer.groups
audit('after B', all_committers)

# -- C: faults ---------------------------------------------------------------------------------------------------------
print(f'\nC. faults; load {lab.load()}')
# C1: another writer takes the slot between the group's opening read and its block
rival = Committer(1, name='rival'); rival.start(); all_committers.append(rival)
def take_slot(head):
    committer.before_commit = None
    assert rival.call(lambda view: view.put(kind='counter', key='rival', body='', n1=head)).outcome == 'committed'
committer.before_commit = take_slot
members = [committer.submit(increment) for _ in range(20)]
for member in members: member.done.wait()
outcomes = sorted({member.outcome for member in members})
state = admin.ok(db, "SELECT argMax(n1, seq) AS n FROM control WHERE kind = 'counter' AND key = 'c' FORMAT JSONEachRow").one()
print(f'  C1 a second writer took the slot: outcomes of the 20 members {outcomes}; the counter is {state["n"]}, as many as were answered committed: '
      f'{500 + sum(1 for m in members if m.outcome == "committed")}')
assert int(state['n']) == 500 + sum(1 for m in members if m.outcome == 'committed') and 'conflict-with-writer' in outcomes
# C2: a member's lease ends between the opening read and the evaluation of the block
base = int(state['n'])
def slow(head): committer.before_commit = None; time.sleep(0.4)
committer.before_commit = slow
soon = lab.now(admin, db) + 250
members = [committer.submit(increment, lease=(soon if n == 2 else lab.FOREVER)) for n in range(6)]
for member in members: member.done.wait()
state = admin.ok(db, "SELECT argMax(n1, seq) AS n FROM control WHERE kind = 'counter' AND key = 'c' FORMAT JSONEachRow").one()
print(f'  C2 the lease of member 3 of 6 ended before the block was evaluated: outcomes {[m.outcome for m in members]}, answers {[m.result for m in members]}; the counter is {state["n"]} (was {base})')
assert [m.outcome for m in members] == ['committed', 'committed', 'lease-ended', 'committed', 'committed', 'committed'] and int(state['n']) == base + 5
# C3: a member's work throws
base = int(state['n'])
def broken(view): view.put(kind='counter', key='c', body='', n1=-1); raise ValueError('refused by its port')
members = [committer.submit(broken if n == 1 else increment) for n in range(4)]
for member in members: member.done.wait()
state = admin.ok(db, "SELECT argMax(n1, seq) AS n FROM control WHERE kind = 'counter' AND key = 'c' FORMAT JSONEachRow").one()
print(f'  C3 the work of member 2 of 4 threw after a write: outcomes {[m.outcome for m in members]}; the counter is {state["n"]} (was {base})')
assert int(state['n']) == base + 3
audit('after C1 to C3', all_committers)
rival.stop = True; rival.join()

# C4: SIGKILL of the server while groups commit
if KILLS and lab.CONTROL:
    answered = {'committed': 0, 'store-unavailable': 0}
    lock, stop_flag = threading.Lock(), [False]
    def submitter(number):
        while not stop_flag[0]:
            member = committer.call(increment)
            with lock: answered[member.outcome] = answered.get(member.outcome, 0) + 1
            if member.outcome != 'committed': time.sleep(0.05)
    threads = [threading.Thread(target=submitter, args=(n,)) for n in range(16)]
    for t in threads: t.start()
    for kill in range(KILLS):
        time.sleep(random.uniform(0.5, 1.5))
        lab.control_command('kill'); time.sleep(random.uniform(0.0, 0.3)); lab.control_command('start')
    time.sleep(1.5); stop_flag[0] = True
    for t in threads: t.join()
    admin.close()
    state = admin.ok(db, "SELECT argMax(n1, seq) AS n FROM control WHERE kind = 'counter' AND key = 'c' FORMAT JSONEachRow").one()
    expected = base + 3 + answered['committed']
    print(f'  C4 {KILLS} kills under 16 submitters: answers {answered}; the counter is {state["n"]}, the count of the members answered committed gives {expected}; '
          f'slots found used up {committer.used_up}; read-backs that the kill cut and that were asked again {committer.lost_readbacks}')
    assert int(state['n']) == expected, 'a member answered otherwise than its block'
    audit('after C4', all_committers)
committer.stop = True; committer.join()
print(f'load at the end {lab.load()}')
lab.drop_database(admin, db)
