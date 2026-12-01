#!/usr/bin/env python3
"""Experiment 03: collection of old versions, consumed headers and unnamed staged rows (the design's section 2).

A  The rule. A log of 1 000 000 row versions in 40 slots and 20 small later ones; floor F = 30. Garbage at F: every
   version at or below F but the newest one at or below F of its key, and that one too when it is a tombstone; every
   header below F. Deleted by lab.collection_rules: the superseded versions, then the tombstones that are alone (the
   order matters beside readers: experiment 03c). The state at every head from F on is compared before and after, and
   so is a head below F.
B  The forms of the delete and what each costs: ALTER DELETE with the rule as a subquery (part A); the superseded
   versions listed and deleted as tuples by ALTER DELETE and by a lightweight DELETE in both modes; reads beside masked
   rows; what makes the bytes go.
C  A slot's token after its block was collected.
D  Staged rows: stages nothing names, deleted by (source, stage); bytes before and after.
E  A kill of the server in the middle of the delete, and the pass run again.
F  The privileges: the engine's five grants and what each collection statement needs beyond them.
"""
import json, random, sys, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
random.seed(3)
admin = lab.Conn(timeout=600)
print(f'server {admin.ok("default", "SELECT version()").text().strip()} load {lab.load()}')
KEYS, SLOTS, FLOOR = 100000, 40, 30


def one(db, text, **kw): return admin.ok(db, text + ' FORMAT JSONEachRow', **kw).one()
def timed(action):
    start = time.perf_counter(); result = action(); return result, (time.perf_counter() - start) * 1000


def build(name):
    db = lab.fresh_database(admin, 'ponygirls_cd_' + name + '_')
    lab.create_engine_tables(admin, db)
    writer, stamp = lab.register(admin, db), lab.now(admin, db)
    for slot in range(1, SLOTS + 1):
        chosen = random.sample(range(KEYS), KEYS // 4)
        changes = [dict(kind='row', key=f'k{key:06d}', body=f'v{slot}-' + 'b' * 120, n1=slot, deleted=(1 if random.random() < 0.05 else 0)) for key in chosen]
        lab.bulk(admin, db, writer, slot, slot - 1, stamp, changes)
    for slot in range(SLOTS + 1, SLOTS + 21):
        lab.bulk(admin, db, writer, slot, slot - 1, stamp, [dict(kind='row', key=f'k{random.randrange(KEYS):06d}', body=f'v{slot}', n1=slot) for _ in range(5)])
    return db, writer, stamp


STATE = ("SELECT count() AS keys, sum(cityHash64(kind, key, newest.1)) AS hash FROM (SELECT kind, key, argMax((body, deleted), seq) AS newest FROM control "
         "WHERE kind != 'commit' AND seq <= {head:UInt64} GROUP BY kind, key) WHERE newest.2 = 0")
SURVIVORS = "SELECT kind, key, max(seq) FROM control WHERE kind != 'commit' AND seq <= {floor} GROUP BY kind, key HAVING argMax(deleted, seq) = 0"
GARBAGE = "kind != 'commit' AND seq <= {floor} AND (kind, key, seq) NOT IN (" + SURVIVORS + ")"   # for counting only
SUPERSEDED, LONE = lab.collection_rules(FLOOR)
def collect(db, wait='2'):
    """The two deletes, each waited for. Returns their times in ms."""
    _, first = timed(lambda: admin.ok(db, "ALTER TABLE control DELETE WHERE " + SUPERSEDED, settings=[('mutations_sync', wait)], seconds=600))
    _, second = timed(lambda: admin.ok(db, "ALTER TABLE control DELETE WHERE " + LONE, settings=[('mutations_sync', wait)], seconds=600))
    return first, second
def state(db, head): return tuple(one(db, STATE, parameters=[('head', str(head))]).values())
def states(db): return {head: state(db, head) for head in [FLOOR - 5, FLOOR - 1] + list(range(FLOOR, SLOTS + 21, 3)) + [SLOTS + 20]}
def size(db, table='control'):
    parts = one('default', f"SELECT count() AS parts, sum(rows) AS rows, sum(bytes_on_disk) AS bytes FROM system.parts WHERE database = '{db}' AND table = '{table}' AND active")
    return f'{parts["rows"]} rows in {parts["parts"]} parts, {int(parts["bytes"]) / 1048576:.1f} MiB'
def visible(db, table='control'): return int(one(db, f'SELECT count() AS n FROM {table}')['n'])
def compare(before, after):
    kept = [head for head in before if head >= FLOOR and before[head] == after[head]]
    changed = [head for head in before if before[head] != after[head]]
    return f'heads from the floor on with the same state {len(kept)} of {len([h for h in before if h >= FLOOR])}; heads whose state changed {changed}'


# -- A ---------------------------------------------------------------------------------------------------------------
db, writer, stamp = build('a')
print(f'\nA. the rule; {size(db)}; load {lab.load()}')
before = states(db)
garbage = int(one(db, "SELECT count() AS n FROM control WHERE " + GARBAGE.format(floor=FLOOR))['n'])
total = visible(db)
first, second = collect(db)
after = states(db)
print(f'  versions that are garbage at floor {FLOOR}: {garbage} of {total}; ALTER DELETE of the superseded versions, waited for: {first:.0f} ms; of the tombstones left alone: {second:.0f} ms; '
      f'left {visible(db)} ({size(db)})')
print('  ' + compare(before, after))
assert all(before[h] == after[h] for h in before if h >= FLOOR) and before[FLOOR - 5] != after[FLOOR - 5] and visible(db) == total - garbage
_, ms = timed(lambda: admin.ok(db, f"ALTER TABLE control DELETE WHERE kind = 'commit' AND seq < {FLOOR}", settings=[('mutations_sync', '2')], seconds=600))
chain = one(db, "SELECT min(seq) AS first, count() AS headers, countIf(prev != seq - 1) AS breaks FROM control WHERE kind = 'commit'")
print(f'  headers below the floor deleted in {ms:.0f} ms: first header {chain["first"]}, headers {chain["headers"]}, headers that do not name the one before them {chain["breaks"]}')
again = int(one(db, "SELECT count() AS n FROM control WHERE " + GARBAGE.format(floor=FLOOR))['n'])
print(f'  the rule asked again finds {again} versions (a second pass has nothing to do)')
assert again == 0 and states(db) == after

# -- C: the token of a slot after each operation of a collector -------------------------------------------------------------
print(f'\nC. is a slot\'s token still used after ...; load {lab.load()}')
def token_after(label, operations, check=7):
    """Ten slots of five rows; `operations` (statements with their settings); then a block of another unit under the
    token of slot `check`: dropped (the token is used) or landed (a second header in the slot)."""
    small = lab.fresh_database(admin, 'ponygirls_cd_c_')
    lab.create_engine_tables(admin, small)
    w, t = lab.register(admin, small), lab.now(admin, small)
    for slot in range(1, 11):
        lab.bulk(admin, small, w, slot, slot - 1, t, [dict(kind='row', key=f'k{slot}-{n}', body='b') for n in range(5)])
    told = []
    for text, settings in operations:
        answer = admin.run(small, text, settings=settings, seconds=300); told.append(answer.told())
    parts = one('default', f"SELECT count() AS n FROM system.parts WHERE database = '{small}' AND table = 'control' AND active")['n']
    answer = admin.run(small, lab.COMMIT, lab.commit_settings(check), rows=lab.block(check, check - 1, 'second', w, lab.now(admin, small), lab.FOREVER, [dict(kind='row', key='second', body='x')]))
    headers = int(one(small, f"SELECT count() AS n FROM control WHERE kind = 'commit' AND key = '{lab.slot_key(check)}'")['n'])
    second = int(one(small, "SELECT count() AS n FROM control WHERE key = 'second'")['n'])
    print(f'  {label}: statements answered {told}, active parts {parts}; the second block under slot-{check}: answered {answer.told()}, '
          f'{"LANDED: the token was free" if second else "dropped: the token is used"} (headers in the slot {headers})')
    lab.drop_database(admin, small)
    return bool(second)
SYNC = [('mutations_sync', '2')]
PATCH = [('lightweight_delete_mode', 'lightweight_update')]
token_after('nothing', [])
token_after('a merge of all parts (OPTIMIZE FINAL)', [('OPTIMIZE TABLE control FINAL', [])])
token_after('a lightweight DELETE (patch parts) of the slot\'s own rows', [("DELETE FROM control WHERE seq = 7", PATCH)])
token_after('a lightweight DELETE (patch parts) of another slot\'s rows', [("DELETE FROM control WHERE seq = 3", PATCH)])
token_after('a lightweight DELETE (alter_update) of another slot\'s rows', [("DELETE FROM control WHERE seq = 3", [('lightweight_delete_mode', 'alter_update')] + SYNC)])
token_after('ALTER DELETE of another slot\'s rows, parts not merged', [("ALTER TABLE control DELETE WHERE seq = 3", SYNC)])
token_after('a merge, then ALTER DELETE of another slot\'s rows in the same part', [('OPTIMIZE TABLE control FINAL', []), ("ALTER TABLE control DELETE WHERE seq = 3", SYNC)])
token_after('ALTER DELETE of the slot\'s own rows, all of them (its part is empty)', [("ALTER TABLE control DELETE WHERE seq = 7", SYNC)])
token_after('a merge, lightweight DELETE (patch) of another slot\'s rows, APPLY DELETED MASK', [('OPTIMIZE TABLE control FINAL', []), ("DELETE FROM control WHERE seq = 3", PATCH), ('ALTER TABLE control APPLY DELETED MASK', SYNC)])
token_after('a merge, lightweight DELETE (patch) of another slot\'s rows, a second merge', [('OPTIMIZE TABLE control FINAL', []), ("DELETE FROM control WHERE seq = 3", PATCH), ('OPTIMIZE TABLE control FINAL', [])])
stamp_now = lab.now(admin, db)
answer = admin.run(db, lab.COMMIT, lab.commit_settings(SLOTS + 21), rows=lab.block(SLOTS + 21, SLOTS + 20, 'next', writer, stamp_now - 61000, lab.FOREVER, [dict(kind='row', key='old', body='old')]))
print(f'  a block stamped 61 s ago, as every block for a slot below a floor would be at the least: answered {answer.told()} ({"not_stale" if "not_stale" in answer.text() else answer.text()[:80]})')
lab.drop_database(admin, db)

# -- B ---------------------------------------------------------------------------------------------------------------
print(f'\nB. forms of the delete; load {lab.load()}')
BIG = [('max_query_size', str(64 * 1024 * 1024))]   # the listed tuples travel in the statement's text (262 144 bytes by default)
LIST = "SELECT kind, key, seq FROM control WHERE " + SUPERSEDED + " ORDER BY kind, key, seq LIMIT {limit} FORMAT JSONEachRow"
def tuples(rows): return ', '.join("('%s', '%s', %s)" % (r['kind'], r['key'], r['seq']) for r in rows)
def point_reads(db, count=200):
    timer = lab.Timer(); conn = lab.Conn()
    for _ in range(count):
        key = f'k{random.randrange(KEYS):06d}'
        timer.time('point', lambda: conn.ok(db, lab.POINT_READ, settings=lab.POINT, parameters=[('kind', 'row'), ('key', key), ('head', str(SLOTS + 20)), ('deadline', str(lab.now(admin, db) + 60000))]))
    return timer.line('point').split(': ', 1)[1]
for label, statement, settings in (
        ('ALTER DELETE of listed versions', 'ALTER TABLE control DELETE WHERE (kind, key, seq) IN ({tuples})', [('mutations_sync', '2')]),
        ('lightweight DELETE, mode alter_update (the default)', 'DELETE FROM control WHERE (kind, key, seq) IN ({tuples})', [('lightweight_delete_mode', 'alter_update'), ('mutations_sync', '2')]),
        ('lightweight DELETE, mode lightweight_update (patch parts)', 'DELETE FROM control WHERE (kind, key, seq) IN ({tuples})', [('lightweight_delete_mode', 'lightweight_update')])):
    db, writer, stamp = build('b')
    before = states(db); start_size = size(db); reads_before = point_reads(db)
    listing, batches, deleting, removed = 0.0, 0, 0.0, 0
    failure = None
    while True:
        answer, ms = timed(lambda: admin.ok(db, LIST.format(floor=FLOOR, limit=50000), seconds=600).rows()); listing += ms
        if not answer: break
        result, ms = timed(lambda: admin.run(db, statement.format(tuples=tuples(answer)), settings=settings + BIG, seconds=600)); deleting += ms
        if not result.acknowledged(): failure = (result.told(), result.text()[:300]); break
        batches += 1; removed += len(answer)
    if failure:
        print(f'  {label}: refused {failure}'); lab.drop_database(admin, db); continue
    middle = states(db)
    assert all(before[h] == middle[h] for h in before if h >= FLOOR)
    print(f'  {label}: {removed} superseded versions in {batches} statements of at most 50 000; listing {listing:.0f} ms, deleting {deleting:.0f} ms')
    print(f'    before: {start_size}; point read: {reads_before}')
    print(f'    after these deletes: {size(db)}, visible rows {visible(db)}; point read: {point_reads(db)}')
    _, last = timed(lambda: admin.ok(db, "ALTER TABLE control DELETE WHERE " + LONE, settings=[('mutations_sync', '2')], seconds=600))
    after = states(db)
    print(f'    then the lone tombstones by ALTER DELETE, {last:.0f} ms: {size(db)}, visible rows {visible(db)}; {compare(before, after)}')
    assert all(before[h] == after[h] for h in before if h >= FLOOR)
    _, ms = timed(lambda: admin.ok(db, 'OPTIMIZE TABLE control FINAL', seconds=600))
    print(f'    OPTIMIZE FINAL {ms:.0f} ms: {size(db)}; point read: {point_reads(db)}; states as before: {states(db) == after}')
    lab.drop_database(admin, db)
db, writer, stamp = build('b')
answer, ms = timed(lambda: admin.run(db, "DELETE FROM control WHERE " + SUPERSEDED, settings=[('lightweight_delete_mode', 'lightweight_update')], seconds=600))
print(f'  lightweight DELETE in mode lightweight_update with the superseded versions as a subquery: answered {answer.told()} in {ms:.0f} ms {answer.text()[:160] if not answer.acknowledged() else ""}; visible rows {visible(db)}')
lab.drop_database(admin, db)

# -- D: staged rows ----------------------------------------------------------------------------------------------------
print(f'\nD. staged rows; load {lab.load()}')
import base64, os as _os
def staged_table():
    d = lab.fresh_database(admin, 'ponygirls_cd_d_')
    admin.ok(d, f"CREATE TABLE messages(source String, stage String, position UInt32, value String) ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}")
    names = [(f'source-{n % 500:04d}', uuid.uuid4().hex) for n in range(1200)]
    for start_ in range(0, len(names), 100):
        rows = [{'source': source, 'stage': stage, 'position': position, 'value': base64.b64encode(_os.urandom(12000)).decode()} for source, stage in names[start_:start_ + 100] for position in range(10)]
        admin.ok(d, 'INSERT INTO messages FORMAT JSONEachRow', settings=lab.stage_settings(uuid.uuid4().hex), rows=lab.lines(rows), seconds=300)
    admin.ok(d, 'OPTIMIZE TABLE messages FINAL', seconds=600)
    return d, names
db, stages = staged_table()
unnamed = stages[::3]
pairs = ', '.join(f"('{source}', '{stage}')" for source, stage in unnamed)
print(f'  staged, values that do not compress: {size(db, "messages")}; {len(stages)} stages of 10 rows of 16 KiB, {len(unnamed)} of them named by nothing')
result, ms = timed(lambda: admin.run(db, f'DELETE FROM messages WHERE (source, stage) IN ({pairs})', settings=[('lightweight_delete_mode', 'lightweight_update')], seconds=600))
print(f'  lightweight DELETE (patch parts) of the unnamed stages: answered {result.told()} in {ms:.0f} ms; visible rows {visible(db, "messages")}; on disk {size(db, "messages")}')
masked = one(db, "SELECT count() AS all_rows, countIf(_row_exists = 0) AS masked FROM messages SETTINGS apply_deleted_mask = 0")
print(f'  read with apply_deleted_mask = 0: {masked}')
for label, statement in (('ALTER TABLE messages APPLY DELETED MASK', 'ALTER TABLE messages APPLY DELETED MASK'), ('ALTER TABLE messages APPLY PATCHES', 'ALTER TABLE messages APPLY PATCHES'),
                         ('OPTIMIZE TABLE messages FINAL', 'OPTIMIZE TABLE messages FINAL')):
    result, ms = timed(lambda: admin.run(db, statement, settings=[('mutations_sync', '2')], seconds=600))
    print(f'  {label}: answered {result.told()} in {ms:.0f} ms {"" if result.acknowledged() else result.text()[:120]}; on disk {size(db, "messages")}')
lab.drop_database(admin, db)
db, stages = staged_table()
pairs = ', '.join(f"('{source}', '{stage}')" for source, stage in stages[::3])
result, ms = timed(lambda: admin.run(db, f'ALTER TABLE messages DELETE WHERE (source, stage) IN ({pairs})', settings=[('mutations_sync', '2')], seconds=600))
print(f'  ALTER DELETE of the unnamed stages, waited for: answered {result.told()} in {ms:.0f} ms; visible rows {visible(db, "messages")}; on disk {size(db, "messages")}')
lab.drop_database(admin, db)

# -- E: a kill in the middle -------------------------------------------------------------------------------------------
if lab.CONTROL:
    print(f'\nE. a kill of the server in the middle of the delete; load {lab.load()}')
    db, writer, stamp = build('e')
    before = states(db); total = visible(db)
    garbage = int(one(db, "SELECT count() AS n FROM control WHERE " + GARBAGE.format(floor=FLOOR))['n'])
    superseded = int(one(db, "SELECT count() AS n FROM control WHERE " + SUPERSEDED)['n'])
    admin.ok(db, "ALTER TABLE control DELETE WHERE " + SUPERSEDED, settings=[('mutations_sync', '0')])
    time.sleep(0.15)
    lab.restart(); admin.close()
    left = visible(db); middle = states(db)
    print(f'  the delete of the superseded versions, not waited for, then the kill. Right after the restart: visible rows {left} (of {total}; superseded {superseded}, garbage {garbage}); {compare(before, middle)}')
    assert all(before[h] == middle[h] for h in before if h >= FLOOR)
    deadline = time.time() + 120
    while time.time() < deadline and visible(db) != total - superseded: time.sleep(0.5)
    mutations = admin.ok('default', f"SELECT mutation_id, is_done FROM system.mutations WHERE database = '{db}' FORMAT JSONEachRow").rows()
    print(f'  later, nothing sent again: visible rows {visible(db)} (expected {total - superseded}); mutations {mutations}')
    admin.ok(db, "ALTER TABLE control DELETE WHERE " + LONE, settings=[('mutations_sync', '2')], seconds=600)
    print(f'  then the lone tombstones: visible rows {visible(db)} (expected {total - garbage}); {compare(before, states(db))}')
    assert visible(db) == total - garbage
    # the listed form, killed between two statements: the pass is simply run again
    lab.drop_database(admin, db)
    db, writer, stamp = build('e')
    before = states(db); total = visible(db)
    listed = admin.ok(db, LIST.format(floor=FLOOR, limit=50000), seconds=600).rows()
    admin.ok(db, 'DELETE FROM control WHERE (kind, key, seq) IN (' + tuples(listed) + ')', settings=[('lightweight_delete_mode', 'lightweight_update')] + BIG, seconds=600)
    lab.restart(); admin.close()
    middle = states(db)
    print(f'  listed form, one statement of 50 000 done, then the kill: visible rows {visible(db)} of {total}; {compare(before, middle)}')
    passes = 0
    while True:
        listed = admin.ok(db, LIST.format(floor=FLOOR, limit=50000), seconds=600).rows()
        if not listed: break
        admin.ok(db, 'DELETE FROM control WHERE (kind, key, seq) IN (' + tuples(listed) + ')', settings=[('lightweight_delete_mode', 'lightweight_update')] + BIG, seconds=600); passes += 1
    admin.ok(db, "ALTER TABLE control DELETE WHERE " + LONE, settings=[('mutations_sync', '2')], seconds=600)
    print(f'  the pass run again: {passes} more statements and the lone tombstones; visible rows {visible(db)}; {compare(before, states(db))}')
    assert all(before[h] == states(db)[h] for h in before if h >= FLOOR)
    lab.drop_database(admin, db)

# -- F: privileges -----------------------------------------------------------------------------------------------------
print(f'\nF. privileges; load {lab.load()}')
db = lab.fresh_database(admin, 'ponygirls_cd_f_')
lab.create_engine_tables(admin, db)
admin.ok(db, f"CREATE TABLE messages(source String, stage String, position UInt32, value String) ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}")
user = 'cd_' + uuid.uuid4().hex[:10]
created = admin.run('default', f"CREATE USER {user} IDENTIFIED WITH no_password HOST LOCAL")
if not created.acknowledged():
    print(f'  this server\'s administrator may not create users ({created.told()} {created.text()[:160]}): not examined here')
else:
    ENGINE_GRANTS = f"CREATE TABLE ON {db}.*, INSERT ON {db}.*, SELECT ON {db}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree"
    STATEMENTS = [
        ('lightweight DELETE on control, mode lightweight_update', "DELETE FROM control WHERE kind = 'none'", [('lightweight_delete_mode', 'lightweight_update')]),
        ('lightweight DELETE on control, mode alter_update', "DELETE FROM control WHERE kind = 'none'", [('lightweight_delete_mode', 'alter_update')]),
        ('ALTER TABLE control DELETE', "ALTER TABLE control DELETE WHERE kind = 'none'", []),
        ('lightweight DELETE on a staged table', "DELETE FROM messages WHERE source = 'none'", [('lightweight_delete_mode', 'lightweight_update')]),
        ('ALTER TABLE messages APPLY DELETED MASK', 'ALTER TABLE messages APPLY DELETED MASK', []),
        ('ALTER TABLE messages APPLY PATCHES', 'ALTER TABLE messages APPLY PATCHES', []),
        ('OPTIMIZE TABLE messages FINAL', 'OPTIMIZE TABLE messages FINAL', []),
        ('read of masked rows (apply_deleted_mask = 0, _row_exists)', 'SELECT countIf(_row_exists = 0) FROM messages SETTINGS apply_deleted_mask = 0', []),
        ('read of system.parts for its own tables', f"SELECT count() FROM system.parts WHERE database = '{db}'", []),
        ('read of system.mutations for its own tables', f"SELECT count() FROM system.mutations WHERE database = '{db}'", []),
        ('TRUNCATE TABLE messages', 'TRUNCATE TABLE messages', []),
        ('ALTER TABLE messages DROP PARTITION', 'ALTER TABLE messages DROP PARTITION tuple()', []),
    ]
    def attempt(grants):
        admin.ok('default', f"GRANT {grants} TO {user} WITH REPLACE OPTION")
        told = []
        for label, text, settings in STATEMENTS:
            answer = lab.Conn().run(db, text, settings=settings, user=user)
            told.append('passes' if answer.acknowledged() else f'refused {answer.told()}')
        return told
    columns = [('the engine\'s five', ENGINE_GRANTS), ('with ALTER DELETE', ENGINE_GRANTS + f", ALTER DELETE ON {db}.*"), ('with ALTER DELETE, ALTER UPDATE', ENGINE_GRANTS + f", ALTER DELETE ON {db}.*, ALTER UPDATE ON {db}.*"),
               ('with those and OPTIMIZE', ENGINE_GRANTS + f", ALTER DELETE ON {db}.*, ALTER UPDATE ON {db}.*, OPTIMIZE ON {db}.*")]
    results = [attempt(grants) for _, grants in columns]
    print('| statement | ' + ' | '.join(name for name, _ in columns) + ' |')
    print('|---|' + '---|' * len(columns))
    for index, (label, _, _) in enumerate(STATEMENTS):
        print(f'| {label} | ' + ' | '.join(result[index] for result in results) + ' |')
    admin.run('default', f'DROP USER IF EXISTS {user}')
lab.drop_database(admin, db)
print(f'load at the end {lab.load()}')
