"""Experiment 03 of docs/drafts/20261202-0009-manure-clickhouse-design.md (not production code).

A pass of Manure's sweeper on the engine (section 2.2, `due`; section 6.2):
A. The ids that may be due, as one statement of an adapter over the listed rows of experiment 02 (expiry at or before
   `now`, or state `uploading`), held equal to a model, page by page, at instants on, just before and just after an
   expiry, over superseded versions and tombstones.
B. The cost of that statement, and of the unit the sweeper opens today for one stored artifact as the engine would run
   it (the opening read, the binding's row, the artifact's head; no block), at 1 000, 10 000 and 100 000 artifacts.

Run from the repository root inside `nix develop .#chronicle`:
  python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=900 \
    python3 docs/drafts/20261202-0009-manure-clickhouse-design/03_sweep.py
"""
import math
import os
import random
import statistics
import struct
import sys
import time
import uuid

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '20261201-1717-chronicle-clickhouse-design'))
import lab  # noqa: E402

lab.EXTRA.append(('use_query_condition_cache', '0'))
rng = random.Random(20261203)
admin = lab.Conn()
print(f"server {admin.ok('default', 'SELECT version() AS v FORMAT JSONEachRow').one()['v']} load {lab.load()}")


def bits(value): return '%016x' % struct.unpack('>Q', struct.pack('>d', value))[0]


def listed(a):
    return dict(kind='manure.listed', key=a['id'], a1=['name', 'internal', a['state'], 'dir', 'user', '', '', '0'], a2=['name', '', ''],
                s1=bits(a['created']), s2=bits(a['expires']) if a['expires'] is not None else '')


DUE = ("SELECT key FROM listed WHERE ((s2 != '' AND s2 <= {now:String}) OR a1[3] = 'uploading') AND key > {after:String} "
       "ORDER BY key LIMIT {limit:UInt64}")


def due(db, head, now, after, limit):
    statement, table_params = lab.snapshot_select(DUE, [('listed', 'manure.listed', '')])
    deadline = int(time.time() * 1000) + 600000
    return [row['key'] for row in admin.ok(db, statement, parameters=table_params + [('snapshot_head', str(head)), ('snapshot_deadline', str(deadline)),
                                                                                       ('now', bits(now)), ('after', after), ('limit', str(limit))]).rows()]


def walk(db, head, now, limit):
    ids, after, statements = [], '', 0
    while True:
        page = due(db, head, now, after, limit); statements += 1
        ids += page
        if len(page) < limit: return ids, statements
        after = page[-1]


# -- A ---------------------------------------------------------------------------------------------------------------
print('\nA. the ids that may be due, against a model')
base = 1764633600.0
instants = [base, math.nextafter(base, math.inf), math.nextafter(base, 0.0), base + 300.0, base + 86400.0]
artifacts = [dict(id=uuid.UUID(int=rng.getrandbits(128)).hex, state=rng.choice(['uploading', 'publishing', 'ready', 'ready', 'ready']),
                  created=base - rng.choice([10.0, 100000.0]), expires=rng.choice([None, None] + instants)) for _ in range(600)]
db = lab.fresh_database(admin, 'ponygirls_md_s_')
lab.create_engine_tables(admin, db)
writer = lab.register(admin, db)
stamp = lab.now(admin, db)
gone = [dict(a, id=uuid.UUID(int=rng.getrandbits(128)).hex, state='uploading') for a in artifacts[:80]]
lab.bulk(admin, db, writer, 1, 0, stamp, [listed(dict(a, state='uploading', expires=1.0)) for a in artifacts] + [listed(a) for a in gone])
lab.bulk(admin, db, writer, 2, 1, stamp, [listed(a) for a in artifacts] + [dict(kind='manure.listed', key=a['id'], deleted=1) for a in gone])
lab.bulk(admin, db, writer, 3, 2, stamp, [listed(dict(a, state='uploading')) for a in artifacts[:40]])
walks = wrong = 0
for now in instants + [base - 1.0, base + 1e9]:
    expected = sorted(a['id'] for a in artifacts if (a['expires'] is not None and now >= a['expires']) or a['state'] == 'uploading')
    for limit in (7, 1000):
        got, statements = walk(db, 2, now, limit)
        walks += 1
        if got != expected:
            wrong += 1; print(f'  DIFFERS at now={now!r} limit={limit}: {len(got)} against {len(expected)}')
    counts = (sum(a['expires'] is not None and now >= a['expires'] for a in artifacts), sum(a['state'] == 'uploading' for a in artifacts), len(expected))
    print(f'  now={now!r}: expired {counts[0]}, uploading {counts[1]}, answered {counts[2]} of {len(artifacts)}')
print(f'  {walks} walks (7 instants, pages of 7 and of 1 000) at head 2: {wrong} differ from the model')
lab.drop_database(admin, db)

# -- B ---------------------------------------------------------------------------------------------------------------
print(f'\nB. cost; load {lab.load()}')


def median(action, runs):
    samples = []
    for _ in range(runs):
        start = time.perf_counter(); action(); samples.append((time.perf_counter() - start) * 1000)
    samples.sort()
    return statistics.median(samples), samples[int(len(samples) * 0.9)]


for count in (1000, 10000, 100000):
    db = lab.fresh_database(admin, 'ponygirls_md_t_')
    lab.create_engine_tables(admin, db)
    writer = lab.register(admin, db)
    ids = ['%032x' % (i * 7919 + 1) for i in range(count)]
    slot = 0
    lab.bulk(admin, db, writer, 1, 0, lab.now(admin, db), [dict(kind='manure.root', key='binding', body='00' * 16)]); slot = 1
    for start in range(0, count, 25000):
        part = ids[start:start + 25000]
        rows = [listed(dict(id=i, state='ready' if n % 100 else 'uploading', created=base, expires=None if n % 4 else base + 1e8)) for n, i in enumerate(part, start)]
        rows += [dict(kind='manure.artifact', key=i, body='x' * 420) for i in part]
        lab.bulk(admin, db, writer, slot + 1, slot, lab.now(admin, db), rows); slot += 1
    statement = median(lambda: due(db, slot, base, '', 1000), 7)
    answered = len(due(db, slot, base, '', 1000))

    def unit():
        head = int(admin.ok(db, lab.HEAD_AND_STAMP, settings=lab.POINT).one()['head'])
        deadline = str(int(time.time() * 1000) + 60000)
        admin.ok(db, lab.POINT_READ, settings=lab.POINT, parameters=[('kind', 'manure.root'), ('key', 'binding'), ('head', str(head)), ('deadline', deadline)]).one()
        admin.ok(db, lab.POINT_READ, settings=lab.POINT, parameters=[('kind', 'manure.artifact'), ('key', rng.choice(ids)), ('head', str(head)), ('deadline', deadline)]).one()
    one = median(unit, 200)
    print(f'  {count} artifacts: the statement of the ids that may be due {statement[0]:.0f} ms (90th {statement[1]:.0f}), {answered} answered in its first page; '
          f'a unit for one stored artifact (opening read, the binding, the head; no block) {one[0]:.1f} ms (90th {one[1]:.1f}), '
          f'so a pass of one such unit an artifact {count * one[0] / 1000:.0f} s; load {lab.load()[0]}')
    lab.drop_database(admin, db)
print(f'\nload at the end {lab.load()}')
