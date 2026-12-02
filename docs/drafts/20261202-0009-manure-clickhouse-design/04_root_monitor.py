"""Experiment 04 of docs/drafts/20261202-0009-manure-clickhouse-design.md (not production code).

What a unit of work on the engine holds of Manure's root monitor (sections 1.3, 2.2 and 6.3). Every unit of work of the
service runs its body inside `RootLease.run`, one Java monitor for the process. The engine makes a unit's opening read
before `work` and a writing unit's block and read-back after it, so with the monitor around `work` every other statement
of every unit is made inside it. Two arrangements of the same units, sent with the engine's statements:

  monitor  one lock of the process (a Python lock standing in for the Java monitor; neither is fair) is held from after
           a unit's opening read to the end of its reads; a writing unit's block and read-back follow its release
  shared   no lock: the lease is validated and not held across a unit's statements

A. Reading units beside each other: 1, 2, 4 and 8 threads (the engine's readers' admission is 8), each making the unit of
   a file request again and again (the opening read, the artifact's head, its manifest, a grant: 4 statements).
B. One writer thread making the unit of a chunk again and again (the opening read; the two rows of the binding; two
   account reads; the head; the file's receipts; a block of two rows; the read-back: 8 statements), alone and beside 8
   such readers.
C. A long read (the opening read and 400 point reads, as a query of 200 hits makes them) beside the writer and 4 readers.

Run from the repository root inside `nix develop .#chronicle`:
  python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=580 \
    python3 docs/drafts/20261202-0009-manure-clickhouse-design/04_root_monitor.py
"""
import contextlib
import hashlib
import os
import random
import statistics
import sys
import threading
import time
import uuid

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '20261201-1717-chronicle-clickhouse-design'))
import lab  # noqa: E402

lab.EXTRA.append(('use_query_condition_cache', '0'))
ARTIFACTS, SECONDS, LONG_READS = 10000, 6.0, 400
rng = random.Random(20261204)
admin = lab.Conn()
print(f"server {admin.ok('default', 'SELECT version() AS v FORMAT JSONEachRow').one()['v']} load {lab.load()}")

db = lab.fresh_database(admin, 'ponygirls_md_m_')
lab.create_engine_tables(admin, db)
writer = lab.register(admin, db)
ids = ['%032x' % (i * 7919 + 1) for i in range(ARTIFACTS)]
uploading = ids[:64]
path = hashlib.sha256(b'file').hexdigest()
slot = 0
rows = [dict(kind='manure.root', key='binding', body='00' * 76), dict(kind='account.token', key='t' * 64, body='x' * 200)]
rows += [dict(kind='account.user', key='%064x' % n, body='x' * 300) for n in range(5)]
rows += [dict(kind='manure.receipt', key=f'{i}/{path}/{offset:020d}', body='x' * 150) for i in uploading for offset in range(12)]
lab.bulk(admin, db, writer, 1, 0, lab.now(admin, db), rows); slot = 1
for start in range(0, ARTIFACTS, 5000):
    part = ids[start:start + 5000]
    rows = [dict(kind='manure.artifact', key=i, body='x' * 420) for i in part] + [dict(kind='manure.manifest', key=i, body='m' * 2048) for i in part]
    rows += [dict(kind='manure.content', key=hashlib.sha256(i.encode()).hexdigest(), body='g' * 300, s1=i) for i in part]
    lab.bulk(admin, db, writer, slot + 1, slot, lab.now(admin, db), rows); slot += 1
print(f'{ARTIFACTS} artifacts (head, manifest of 2 KiB, one grant each), {len(uploading)} uploads of 12 receipts, head {slot}; load {lab.load()[0]}')

RANGE = lab.range_read()


def opening(conn):
    answer = conn.ok(db, lab.HEAD_AND_STAMP, settings=lab.POINT).one()
    return int(answer['head']), int(answer['stamp'])


def point(conn, head, deadline, kind, key):
    return conn.ok(db, lab.POINT_READ, settings=lab.POINT, parameters=[('kind', kind), ('key', key), ('head', str(head)), ('deadline', str(deadline))]).rows()


def ranged(conn, head, deadline, kind, prefix, limit=1000):
    return conn.ok(db, RANGE, settings=lab.POINT, parameters=[('kind', kind), ('prefix', prefix), ('head', str(head)), ('deadline', str(deadline)), ('limit', str(limit))]).rows()


def read_unit(conn, lock, pick):
    head, stamp = opening(conn)
    artifact = pick.choice(ids)
    with lock:
        assert point(conn, head, stamp + 60000, 'manure.artifact', artifact)
        assert point(conn, head, stamp + 60000, 'manure.manifest', artifact)
        assert point(conn, head, stamp + 60000, 'manure.content', hashlib.sha256(artifact.encode()).hexdigest())


def long_read(conn, lock, pick):
    head, stamp = opening(conn)
    with lock:
        for _ in range(LONG_READS // 2):
            artifact = pick.choice(ids)
            point(conn, head, stamp + 60000, 'manure.artifact', artifact)
            point(conn, head, stamp + 60000, 'manure.content', hashlib.sha256(artifact.encode()).hexdigest())


def chunk_unit(conn, lock, pick, offsets):
    head, stamp = opening(conn)
    artifact = pick.choice(uploading)
    with lock:
        assert len(ranged(conn, head, stamp + 60000, 'manure.root', '')) == 1
        assert len(ranged(conn, head, stamp + 60000, 'account.user', '')) == 5
        assert point(conn, head, stamp + 60000, 'account.token', 't' * 64)
        assert point(conn, head, stamp + 60000, 'manure.artifact', artifact)
        ranged(conn, head, stamp + 60000, 'manure.receipt', f'{artifact}/{path}/')
    offsets[artifact] = offsets.get(artifact, 11) + 1
    commit = uuid.uuid4().hex
    changes = [dict(kind='manure.artifact', key=artifact, body='x' * 420), dict(kind='manure.receipt', key=f'{artifact}/{path}/{offsets[artifact]:020d}', body='x' * 150)]
    answer = conn.run(db, lab.COMMIT, lab.commit_settings(head + 1), rows=lab.block(head + 1, head, commit, writer, stamp, lab.FOREVER, changes))
    assert answer.acknowledged(), (answer.told(), answer.text()[:300])
    assert conn.ok(db, lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(head + 1))]).one()['holders'] == [commit]


class Worker(threading.Thread):
    """Makes one kind of unit again and again until told to stop; keeps when each began and how long it took."""
    def __init__(self, name, unit, seed):
        super().__init__(daemon=True)
        self.label, self.unit, self.pick, self.conn, self.done, self.failure = name, unit, random.Random(seed), lab.Conn(), [], None

    def run(self):
        try:
            while not stop.is_set():
                began = time.perf_counter(); self.unit(self.conn, self.pick); self.done.append((began, time.perf_counter() - began))
        except BaseException as error:  # noqa: BLE001
            self.failure = error
        finally:
            self.conn.close()


def figures(workers, seconds):
    took = sorted(duration * 1000 for worker in workers for _, duration in worker.done)
    if not took: return 'none finished'
    return f'{len(took) / seconds:6.1f} units/s, a unit {statistics.median(took):6.1f} ms at the median, {took[int(len(took) * 0.9)]:6.1f} at the 90th, {took[-1]:7.1f} the longest'


def measure(lock, readers, with_writer, long_at=None):
    """Runs the workers for SECONDS (longer with a long read); returns (reader workers, writer workers, the long read's span)."""
    global stop
    stop = threading.Event()
    offsets = {}
    reading = [Worker('reader', lambda conn, pick: read_unit(conn, lock, pick), 100 + n) for n in range(readers)]
    writing = [Worker('writer', lambda conn, pick: chunk_unit(conn, lock, pick, offsets), 7)] if with_writer else []
    for worker in reading + writing: worker.start()
    began, span = time.perf_counter(), None
    if long_at is not None:
        time.sleep(long_at)
        conn, start = lab.Conn(), time.perf_counter()
        long_read(conn, lock, random.Random(3)); span = (start, time.perf_counter()); conn.close()
        time.sleep(long_at)
    else:
        time.sleep(SECONDS)
    stop.set()
    for worker in reading + writing: worker.join(120)
    for worker in reading + writing:
        if worker.failure is not None: raise worker.failure
    return reading, writing, span, time.perf_counter() - began


ARRANGEMENTS = [('monitor', threading.Lock), ('shared', contextlib.nullcontext)]

print('\nA. reading units beside each other (a file request: the opening read, head, manifest, grant)')
for readers in (1, 2, 4, 8):
    for name, make in ARRANGEMENTS:
        reading, _, _, seconds = measure(make(), readers, False)
        print(f'  {readers} readers, {name:7}: {figures(reading, seconds)}; load {lab.load()[0]}')

print('\nB. the unit of a chunk (8 statements, one writer), alone and beside 8 readers')
_, writing, _, seconds = measure(contextlib.nullcontext(), 0, True)
print(f'  alone           : {figures(writing, seconds)}; load {lab.load()[0]}')
for name, make in ARRANGEMENTS:
    reading, writing, _, seconds = measure(make(), 8, True)
    print(f'  beside 8, {name:7}: the writer {figures(writing, seconds)}')
    print(f'                     the readers {figures(reading, seconds)}; load {lab.load()[0]}')

print(f'\nC. a long read (the opening read and {LONG_READS} point reads) beside the writer and 4 readers')
for name, make in ARRANGEMENTS:
    reading, writing, span, seconds = measure(make(), 4, True, long_at=2.0)

    def during(workers):
        inside = [duration * 1000 for worker in workers for began, duration in worker.done if began < span[1] and began + duration > span[0]]
        ended = sum(1 for worker in workers for began, duration in worker.done if span[0] <= began + duration <= span[1])
        return f'{ended} units ended during it, the longest that met it {max(inside):7.1f} ms' if inside else 'no unit met it'
    print(f'  {name:7}: the long read took {(span[1] - span[0]) * 1000:7.1f} ms; the writer: {during(writing)}; the readers: {during(reading)}; load {lab.load()[0]}')

lab.drop_database(admin, db)
print(f'\nload at the end {lab.load()}')
