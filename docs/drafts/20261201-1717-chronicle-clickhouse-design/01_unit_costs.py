#!/usr/bin/env python3
"""Experiment 01: what Chronicle's most frequent writing units cost on the engine as it is (one unit at a time).

A `control` table filled with Chronicle-shaped state (section 1 of the design: users, targets, preferences, sources,
revisions, jobs, the queue's index rows, checkpoints, ledger rows, collectors, uploads) and three staged tables. Each
unit is run as the engine runs it: opening read (head and clock), the unit's reads at that head, staged INSERTs,
one block under the slot's token, the read-back. Three forms of the reads: `naive`, one statement of the engine for each
row or range read (view.get, view.range); `tables`, one statement of the adapter (view.select) with one declared table for
each row of the unit's authority, which is what the engine offers today; `one scan`, one statement that reads every row
and range of the unit in one pass over `control` (keys and prefixes as one disjunction on the primary key): what an
engine operation "several reads in one statement" (the design's 5.9) would send. It is not built.

Usage: 01_unit_costs.py [units per shape, default 200] [condition-cache-off]
"""
import json, random, sys, time, uuid
import lab

N = int(sys.argv[1]) if len(sys.argv) > 1 else 200
# `condition-cache-off` as the second argument: every statement with use_query_condition_cache = 0, to see whether the
# server's query condition cache (on by default; the engine does not send the setting) is in the figures
CACHE_OFF = len(sys.argv) > 2 and sys.argv[2] == 'condition-cache-off'
if CACHE_OFF: lab.EXTRA.append(('use_query_condition_cache', '0'))
USERS, SOURCES_PER_USER, OPEN_JOBS, CHECKPOINTS, COLLECTORS = 200, 100, 2000, 200000, 400
random.seed(1)
conn = lab.Conn()
db = lab.fresh_database(conn)
print(f'server {conn.ok("default", "SELECT version()").text().strip()} database {db} load {lab.load()}; use_query_condition_cache {"0, sent with every statement" if CACHE_OFF else "as the server has it (1): the engine does not send it"}')
lab.create_engine_tables(conn, db)
for name, columns, order in (
        ('messages', 'position UInt32, message_id String, value String, fold String', 'position'),
        ('raw', 'file UInt32, ordinal UInt32, bytes String', 'file, ordinal'),
        ('payloads', 'ordinal UInt32, body String', 'ordinal')):
    conn.ok(db, f"CREATE TABLE {name}(source String, stage String, {columns}) ENGINE = MergeTree ORDER BY (source, stage, {order}) {lab.STAGED_SETTINGS}")
writer = lab.register(conn, db)
stamp = lab.now(conn, db)

# -- fill ----------------------------------------------------------------------------------------------------------
users = [f'user-{u:04d}' for u in range(USERS)]
sources = [(f'{uuid.UUID(int=random.getrandbits(128))}', users[n % USERS]) for n in range(USERS * SOURCES_PER_USER)]
jobs = []
changes = []
for user in users:
    changes += [dict(kind='user', key=user, body=json.dumps({'login': user, 'enabled': True}), s1=user),
                dict(kind='target', key=user, body='{"profile":"p1"}', n1=3), dict(kind='pref', key=user, body='{"on":true}', n1=1)]
for index in range(COLLECTORS):
    changes.append(dict(kind='collector', key=f'{users[index % USERS]}/collector-{index:04d}', body='{"sequence":1}' + 'x' * 600, n1=1))
for index, (source, owner) in enumerate(sources):
    job = str(uuid.UUID(int=random.getrandbits(128)))
    jobs.append((job, source, owner))
    changes += [dict(kind='src', key=source, body=json.dumps({'owner': owner, 'head': 2, 'published': None}), s1=owner, n1=2),
                dict(kind='rev', key=f'{source}/0000000001', body='{"messages":40}' + 'm' * 300, n1=40),
                dict(kind='rev', key=f'{source}/0000000002', body='{"messages":80}' + 'm' * 300, n1=80),
                dict(kind='job', key=job, body=json.dumps({'state': 'Complete', 'fence': 3, 'source': source}) + 'j' * 200, s1=owner, n1=3),
                dict(kind='jobkey', key=f'{source}/0000000002/p1', body=job)]
slot, prev = 0, 0
def flush():
    global slot, prev, changes
    while changes:
        part, changes = changes[:100000], changes[100000:]
        slot += 1; lab.bulk(conn, db, writer, slot, prev, stamp, part); prev = slot
flush()
# every job passed through the queue's index once (a row and its tombstone); OPEN_JOBS are waiting now
open_jobs = jobs[:OPEN_JOBS]
for index, (job, source, owner) in enumerate(jobs):
    changes.append(dict(kind='jobq', key=job, body='', s1=owner, s2='p1', n1=0, t1=(stamp - index) * 1000, a1=['fresh']))
flush()
for job, source, owner in jobs[OPEN_JOBS:]:
    changes.append(dict(kind='jobq', key=job, deleted=1))
for job, source, owner in open_jobs:
    changes.append(dict(kind='job', key=job, body=json.dumps({'state': 'Queued', 'fence': 4, 'source': source}) + 'j' * 200, s1=owner, n1=4))
flush()
for index in range(CHECKPOINTS):
    job = jobs[index % len(jobs)][0]
    changes.append(dict(kind='ckpt', key=f'{job}/A/{index // len(jobs):05d}/0', body='stage-x', s1='h' * 64))
flush()
rows = int(conn.ok(db, 'SELECT count() AS n FROM control FORMAT JSONEachRow').one()['n'])
print(f'filled: {rows} rows of control in {slot} blocks; users {USERS}, sources {len(sources)}, open jobs {OPEN_JOBS}, checkpoints {CHECKPOINTS}')
conn.ok(db, 'OPTIMIZE TABLE control FINAL', seconds=300)
parts = conn.ok('default', f"SELECT count() AS n, sum(bytes_on_disk) AS b FROM system.parts WHERE database = '{db}' AND table = 'control' AND active FORMAT JSONEachRow").one()
print(f'control after OPTIMIZE FINAL: {parts["n"]} part(s), {int(parts["b"]) / 1048576:.1f} MiB on disk')

# -- the units -----------------------------------------------------------------------------------------------------
timer = lab.Timer()
head = slot

def opening():
    answer = timer.time('opening read', lambda: conn.ok(db, lab.HEAD_AND_STAMP, settings=lab.POINT).one())
    return int(answer['head']), int(answer['stamp'])

def point(kind, key, head, stamp):
    return timer.time('point read', lambda: conn.ok(db, lab.POINT_READ, settings=lab.POINT, parameters=[('kind', kind), ('key', key), ('head', str(head)), ('deadline', str(stamp + 60000))]).rows())

def ranged(kind, prefix, head, stamp, limit=100, name='range read'):
    return timer.time(name, lambda: conn.ok(db, lab.range_read(), parameters=[('kind', kind), ('prefix', prefix), ('limit', str(limit)), ('head', str(head)), ('deadline', str(stamp + 60000))]).rows())

def select(text, tables, head, stamp, name, extra=()):
    statement, parameters = lab.snapshot_select(text, tables)
    return timer.time(name, lambda: conn.ok(db, statement, settings=[('readonly', '2')], parameters=parameters + [('snapshot_head', str(head)), ('snapshot_deadline', str(stamp + 60000))] + list(extra)).rows())

def scan(points, ranges, head, stamp, name='one scan of control (all reads of the unit)', explain=False):
    """Every row (kind, key) and every range (kind, prefix) of a unit in one pass: newest version per key at the head."""
    terms, parameters = [], [('head', str(head)), ('deadline', str(stamp + 60000))]
    for index, (kind, key) in enumerate(points):
        terms.append(f"(kind = {{pk{index}:String}} AND key = {{pv{index}:String}})"); parameters += [(f'pk{index}', kind), (f'pv{index}', key)]
    for index, (kind, prefix) in enumerate(ranges):
        terms.append(f"(kind = {{rk{index}:String}} AND startsWith(key, {{rv{index}:String}}))"); parameters += [(f'rk{index}', kind), (f'rv{index}', prefix)]
    text = (f"SELECT kind, key, newest.1 AS body, newest.2 AS s1, newest.3 AS n1 FROM (SELECT kind, key, argMax((body, s1, n1, deleted), seq) AS newest FROM control "
            f"WHERE ({' OR '.join(terms)}) AND seq <= {{head:UInt64}} AND {lab.ALIVE} GROUP BY kind, key) WHERE newest.4 = 0 ORDER BY kind, key")
    if explain:
        return conn.ok(db, 'EXPLAIN indexes = 1 ' + text, parameters=parameters).text()
    return timer.time(name, lambda: conn.ok(db, text + ' FORMAT JSONEachRow', settings=lab.POINT, parameters=parameters).rows())

def staged(table, rows_, name):
    return timer.time(name, lambda: conn.ok(db, f'INSERT INTO {table} FORMAT JSONEachRow', settings=lab.stage_settings(uuid.uuid4().hex + '/1'), rows=lab.lines(rows_)))

def commit(head, stamp, changes, valid_until=lab.FOREVER):
    global slot
    commit_id = uuid.uuid4().hex
    answer = timer.time('commit INSERT', lambda: conn.run(db, lab.COMMIT, lab.commit_settings(head + 1), rows=lab.block(head + 1, head, commit_id, writer, stamp, valid_until, changes)))
    assert answer.acknowledged(), (answer.told(), answer.text()[:300])
    holders = timer.time('read-back', lambda: conn.ok(db, lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(head + 1))]).one()['holders'])
    assert holders == [commit_id], holders
    slot = head + 1

def authority_keys(job, source, owner):
    return [('job', job), ('src', source), ('rev', f'{source}/0000000002'), ('user', owner), ('target', owner), ('pref', owner)]

def authority(job, source, owner, head, stamp, combined):
    """The rows every write of a claim compares (inventory 7.2): job, source, head revision, user, target, preference."""
    keys = authority_keys(job, source, owner)
    if not combined:
        return [point(kind, key, head, stamp) for kind, key in keys]
    text = ' UNION ALL '.join(f"SELECT '{kind}' AS kind, key, body, s1, n1 FROM t{index} WHERE key = {{k{index}:String}}" for index, (kind, _) in enumerate(keys))
    found = select(text, [(f't{index}', kind, key) for index, (kind, key) in enumerate(keys)], head, stamp, 'authority read (6 rows, one statement)',
                   extra=[(f'k{index}', key) for index, (_, key) in enumerate(keys)])
    assert len(found) == 6, found
    return found

def job_row(job, source, owner, fence, lease):
    return dict(kind='job', key=job, body=json.dumps({'state': 'Running', 'fence': fence, 'source': source}) + 'j' * 200, s1=owner, n1=fence, t1=lease * 1000)

def collector_report(index, form):
    owner = users[index % USERS]; key = f'{owner}/collector-{index % COLLECTORS:04d}'
    head, stamp = opening()
    if form == 2: assert len(scan([('user', owner), ('collector', key)], [], head, stamp)) == 2
    elif form == 1:
        select("SELECT 'user' AS kind, key, body FROM t0 WHERE key = {k0:String} UNION ALL SELECT 'collector', key, body FROM t1 WHERE key = {k1:String}",
               [('t0', 'user', owner), ('t1', 'collector', key)], head, stamp, 'collector read (2 rows, one statement of 2 tables)', extra=[('k0', owner), ('k1', key)])
    else:
        point('user', owner, head, stamp); point('collector', key, head, stamp)
    commit(head, stamp, [dict(kind='collector', key=key, body=json.dumps({'sequence': index}) + 'x' * 600, n1=index)])

def renew(index, form):
    job, source, owner = open_jobs[index % OPEN_JOBS]
    head, stamp = opening()
    if form == 2: assert len(scan(authority_keys(job, source, owner), [], head, stamp)) == 6
    else: authority(job, source, owner, head, stamp, form == 1)
    commit(head, stamp, [job_row(job, source, owner, 5, stamp + 300000)], valid_until=stamp + 300000)

def accept(index, form):
    job, source, owner = open_jobs[index % OPEN_JOBS]
    stage = uuid.uuid4().hex
    staged('payloads', [{'source': job, 'stage': stage, 'ordinal': 0, 'body': 'd' * 8192}], 'staged INSERT (one value, 8 KiB)')
    head, stamp = opening()
    if form == 2: assert len(scan(authority_keys(job, source, owner), [('att', f'{job}/00007/')], head, stamp)) >= 6
    else:
        authority(job, source, owner, head, stamp, form == 1)
        ranged('att', f'{job}/00007/', head, stamp)
    commit(head, stamp, [dict(kind='ckpt', key=f'{job}/A/{index:05d}x/0', body=stage, s1='h' * 64), dict(kind='att', key=f'{job}/00007/{index:05d}', body='{"accepted":true}'),
                         job_row(job, source, owner, 5, stamp + 300000), dict(kind='partial', key=f'{job}/00007', deleted=1)], valid_until=stamp + 300000)

CANDIDATES = ("SELECT key, s1 AS owner, t1 FROM q WHERE s2 IN ('p1') AND s1 IN (SELECT key FROM u) ORDER BY t1 ASC, key ASC LIMIT 8")
def claim(index, form):
    head, stamp = opening()
    found = select(CANDIDATES, [('q', 'jobq', ''), ('u', 'user', '')], head, stamp, 'claim: candidates (the queue index of 20 000 keys, 2 000 live, and the users)')
    job = found[index % len(found)]['key']
    source, owner = next((s, o) for j, s, o in open_jobs if j == job)
    if form == 2: assert len(scan(authority_keys(job, source, owner), [('jobsrc', f'{source}/')], head, stamp)) >= 6
    else:
        authority(job, source, owner, head, stamp, form == 1)
        ranged('jobsrc', f'{source}/', head, stamp)
    commit(head, stamp, [job_row(job, source, owner, 6, stamp + 300000), dict(kind='jobq', key=job, body='', s1=owner, s2='p1', n1=1, t1=stamp * 1000, a1=['fresh'])])

def upload_part(index, form):
    job, source, owner = jobs[OPEN_JOBS + index]
    stage = uuid.uuid4().hex
    staged('messages', [{'source': source, 'stage': stage, 'position': n, 'message_id': f'm{n}', 'value': 'v' * 2000, 'fold': 'f' * 1000} for n in range(50)], 'staged INSERT (50 messages, 150 KiB)')
    staged('raw', [{'source': source, 'stage': stage, 'file': 0, 'ordinal': n, 'bytes': 'r' * 262144} for n in range(4)], 'staged INSERT (raw, 4 segments of 256 KiB)')
    head, stamp = opening()
    upload = f'upload-{index}'
    if form == 2: assert len(scan([('user', owner), ('src', source), ('upload', upload)], [('uploadlive', owner + '/')], head, stamp)) >= 2
    elif form == 1:
        select("SELECT 'user' AS kind, key FROM t0 WHERE key = {k0:String} UNION ALL SELECT 'src', key FROM t1 WHERE key = {k1:String} UNION ALL SELECT 'upload', key FROM t2 WHERE key = {k2:String} "
               "UNION ALL SELECT 'live', key FROM t3", [('t0', 'user', owner), ('t1', 'src', source), ('t2', 'upload', upload), ('t3', 'uploadlive', owner + '/')], head, stamp,
               'upload read (3 rows and the live attempts, one statement of 4 tables)', extra=[('k0', owner), ('k1', source), ('k2', upload)])
    else:
        point('user', owner, head, stamp); point('src', source, head, stamp); point('upload', upload, head, stamp); ranged('uploadlive', owner + '/', head, stamp)
    commit(head, stamp, [dict(kind='upload', key=upload, body='{"phase":"Open","parts":1}' + 'u' * 300, s1=owner, t1=(stamp + 600000) * 1000),
                         dict(kind='part', key=f'{upload}/00000', body=stage, s1='d' * 64), dict(kind='uploadlive', key=f'{owner}/{upload}', body='')])

def upload_commit(index, form):
    job, source, owner = jobs[OPEN_JOBS + index]
    upload = f'upload-{index}'
    head, stamp = opening()
    if form == 2:
        assert len(scan(authority_keys(job, source, owner) + [('upload', upload), ('receipt', f'{source}/r{index}')], [('part', upload + '/'), ('jobsrc', source + '/')], head, stamp)) >= 6
    else:
        authority(job, source, owner, head, stamp, form == 1)
        if form == 1:
            select("SELECT 'upload' AS kind, key, body FROM t0 WHERE key = {k0:String} UNION ALL SELECT 'part', key, body FROM t1 UNION ALL SELECT 'receipt', key, body FROM t2 WHERE key = {k2:String} "
                   "UNION ALL SELECT 'jobsrc', key, body FROM t3", [('t0', 'upload', upload), ('t1', 'part', upload + '/'), ('t2', 'receipt', f'{source}/r{index}'), ('t3', 'jobsrc', source + '/')], head, stamp,
                   'commit read (upload, parts, receipt, jobs of the source; one statement of 4 tables)', extra=[('k0', upload), ('k2', f'{source}/r{index}')])
        else:
            point('upload', upload, head, stamp); ranged('part', upload + '/', head, stamp); point('receipt', f'{source}/r{index}', head, stamp); ranged('jobsrc', source + '/', head, stamp)
    new_job = str(uuid.uuid4())
    commit(head, stamp, [dict(kind='rev', key=f'{source}/0000000003', body='{"messages":130}' + 'm' * 300, n1=130), dict(kind='src', key=source, body=json.dumps({'owner': owner, 'head': 3}), s1=owner, n1=3),
                         dict(kind='epoch', key=f'{source}/1', body='{"stages":["a","b"]}'), dict(kind='job', key=job, body='{"state":"Failed","error":"superseded-revision"}', s1=owner, n1=7),
                         dict(kind='job', key=new_job, body='{"state":"Queued"}' + 'j' * 200, s1=owner, n1=1), dict(kind='jobq', key=new_job, body='', s1=owner, s2='p1', t1=stamp * 1000, a1=['fresh']),
                         dict(kind='jobkey', key=f'{source}/0000000003/p1', body=new_job), dict(kind='jobsrc', key=f'{source}/{new_job}', body=''),
                         dict(kind='receipt', key=f'{source}/r{index}', body='{"revision":3}'), dict(kind='upload', key=upload, body='{"phase":"Committed"}', s1=owner),
                         dict(kind='uploadlive', key=f'{owner}/{upload}', deleted=1)])

SHAPES = [('collector progress report (1 row)', collector_report), ('lease renewal (1 row)', renew), ('accepted annotation (1 value staged, 4 rows)', accept),
          ('claim, waiting order (2 rows)', claim), ('upload part (2 staged INSERTs, 3 rows)', upload_part), ('upload commit: the head switch (11 rows)', upload_commit)]
job0, source0, owner0 = open_jobs[0]
print('plan of the one scan (a renewal\'s six rows and one range):')
print(scan(authority_keys(job0, source0, owner0), [('att', f'{job0}/00007/')], head, stamp, explain=True))
print(f'\nunits: {N} of each shape, one after another, one kept connection; load before {lab.load()}')
print('| unit | reads | mean ms per unit | units per second | p50 | p99 |')
print('|---|---|---|---|---|---|')
for name, shape in SHAPES:
    for form, label in enumerate(('naive', 'tables', 'one scan')):
        durations = []
        for index in range(N):
            start = time.perf_counter(); shape(index + form * N, form); durations.append((time.perf_counter() - start) * 1000)
        p50, p90, p99, mean = lab.quantiles(durations)
        print(f'| {name} | {label} | {mean:.1f} | {1000 / mean:.1f} | {p50:.1f} | {p99:.1f} |', flush=True)
print(f'\nstatements (ms), over all units; load after {lab.load()}')
for name in sorted(timer.samples): print('  ' + timer.line(name))
rows = int(conn.ok(db, 'SELECT count() AS n FROM control FORMAT JSONEachRow').one()['n'])
parts = conn.ok('default', f"SELECT count() AS n FROM system.parts WHERE database = '{db}' AND table = 'control' AND active FORMAT JSONEachRow").one()
print(f'control at the end: {rows} rows, {parts["n"]} active parts')
lab.drop_database(conn, db)
