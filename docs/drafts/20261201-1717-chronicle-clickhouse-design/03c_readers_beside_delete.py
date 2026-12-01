#!/usr/bin/env python3
"""Experiment 03c: readers and a writer beside a collector.

The log of experiment 03 (1 000 000 versions in 40 slots, floor 30). Four readers ask, without pause, for the state at
heads from the floor on (a hash over every key's newest version at that head); one writer commits small units by the
engine's protocol (opening read, block, read-back) and checks each read-back; meanwhile the collector runs its pass in
16 key ranges, then deletes the headers below the floor, then runs a second pass. Every reader's answer must be the
answer of the same head before the pass; every commit must be found in its slot.

Two forms of the pass (argument `one` or `two`, default `two`):
  one  the rule as ONE statement for a range: every version at or below the floor but the newest live one of its key.
       This is what experiment 03 first ran. It is WRONG beside readers: a mutation rewrites part after part, and a
       tombstone whose part is rewritten before the part of an older version of its key lets that version be read.
  two  lab.collection_rules: the superseded versions first, waited for; then the tombstones that are alone.
"""
import random, sys, threading, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
FORM = sys.argv[1] if len(sys.argv) > 1 else 'two' 
random.seed(34)
admin = lab.Conn(timeout=600)
print(f'server {admin.ok("default", "SELECT version()").text().strip()} load {lab.load()}')
KEYS, SLOTS, FLOOR = 100000, 40, 30
db = lab.fresh_database(admin, 'ponygirls_cd_r_')
lab.create_engine_tables(admin, db)
writer, stamp = lab.register(admin, db), lab.now(admin, db)
for slot in range(1, SLOTS + 1):
    chosen = random.sample(range(KEYS), KEYS // 4)
    lab.bulk(admin, db, writer, slot, slot - 1, stamp, [dict(kind='row', key=f'k{key:06d}', body=f'v{slot}-' + 'b' * 120, n1=slot, deleted=(1 if random.random() < 0.05 else 0)) for key in chosen])
STATE = ("SELECT count() AS keys, sum(cityHash64(kind, key, newest.1)) AS hash FROM (SELECT kind, key, argMax((body, deleted), seq) AS newest FROM control "
         "WHERE kind = 'row' AND seq <= {head:UInt64} GROUP BY kind, key) WHERE newest.2 = 0 FORMAT JSONEachRow")
HEADS = list(range(FLOOR, SLOTS + 1))
def state(conn, head): return tuple(conn.ok(db, STATE, parameters=[('head', str(head))]).one().values())
before = {head: state(admin, head) for head in HEADS}
print(f'before: {admin.ok(db, "SELECT count() AS n FROM control FORMAT JSONEachRow").one()["n"]} rows; states of {len(HEADS)} heads recorded')

stop, wrong, reads, commits, lock = [False], [], [0], [0], threading.Lock()
def reader(number):
    conn, rng = lab.Conn(), random.Random(number)
    while not stop[0]:
        head = rng.choice(HEADS)
        got = state(conn, head)
        with lock:
            reads[0] += 1
            if got != before[head]: wrong.append((head, got, before[head]))
def committer():
    conn = lab.Conn(); session = lab.register(conn, db)
    while not stop[0]:
        opened = conn.ok(db, lab.HEAD_AND_STAMP, settings=lab.POINT).one(); head, now = int(opened['head']), int(opened['stamp'])
        commit_id = uuid.uuid4().hex
        answer = conn.run(db, lab.COMMIT, lab.commit_settings(head + 1), rows=lab.block(head + 1, head, commit_id, session, now, lab.FOREVER, [dict(kind='late', key=f'x{head}', body='x')]))
        assert answer.acknowledged(), answer.text()[:300]
        holders = conn.ok(db, lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(head + 1))]).one()['holders']
        assert holders == [commit_id], (head + 1, holders)
        with lock: commits[0] += 1
threads = [threading.Thread(target=reader, args=(n,)) for n in range(4)] + [threading.Thread(target=committer)]
for t in threads: t.start()
time.sleep(1.0)
SURVIVORS = "SELECT kind, key, max(seq) FROM control WHERE kind != 'commit' AND seq <= {floor} AND key >= '{low}' AND key < '{high}' GROUP BY kind, key HAVING argMax(deleted, seq) = 0"
ONE = "kind != 'commit' AND seq <= {floor} AND key >= '{low}' AND key < '{high}' AND (kind, key, seq) NOT IN (" + SURVIVORS + ")"
bounds = [f'k{n:06d}' for n in range(0, KEYS, KEYS // 16)] + ['l']
started = time.perf_counter(); statements = 0
for passes in (1, 2):
    for low, high in zip(bounds, bounds[1:]):
        if FORM == 'one':
            rules = [ONE.format(floor=FLOOR, low=low, high=high)]
        else:
            rules = lab.collection_rules(FLOOR, f"key >= '{low}' AND key < '{high}'")
        for rule in rules:
            admin.ok(db, "ALTER TABLE control DELETE WHERE " + rule, settings=[('mutations_sync', '2')], seconds=600); statements += 1
    admin.ok(db, f"ALTER TABLE control DELETE WHERE kind = 'commit' AND seq < {FLOOR}", settings=[('mutations_sync', '2')], seconds=600); statements += 1
elapsed = time.perf_counter() - started
time.sleep(1.0); stop[0] = True
for t in threads: t.join()
after = {head: state(admin, head) for head in HEADS}
chain = admin.ok(db, "SELECT min(seq) AS first, count() AS headers, countIf(prev != seq - 1) AS breaks FROM control WHERE kind = 'commit' FORMAT JSONEachRow").one()
print(f'form {FORM}: the pass twice ({statements} statements) in {elapsed:.1f} s beside 4 readers and a writer: {reads[0]} reads of a state from the floor on, of which wrong {len(wrong)}; '
      f'{commits[0]} units committed and found in their slots; states after as before: {after == before}')
print(f'left: {admin.ok(db, "SELECT count() AS n FROM control FORMAT JSONEachRow").one()["n"]} rows; chain: {chain}')
for head, got, expected in wrong[:3]: print(f'  a wrong read: head {head}: keys and hash {got}, before the pass {expected}')
assert after == before and (FORM == 'one' or not wrong)
print(f'load at the end {lab.load()}')
lab.drop_database(admin, db)
