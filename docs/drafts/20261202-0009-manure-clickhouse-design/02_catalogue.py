"""Experiment 02 of docs/drafts/20261202-0009-manure-clickhouse-design.md (not production code).

Manure's catalogue page, its admission sums and its creator check as statements of an adapter at a unit's snapshot
(`view.select` over the engine's table expression of one kind), with the artifact's head encoded in the typed columns:
  key the id; a1 = [name, visibility, state, kind, creator, hostname or '', project path or '', reserved bytes] ++ tags;
  a2 = [fold(name), fold(hostname) or '', fold(project path) or ''] ++ fold(tags); n1 total bytes; n2 file count;
  s1, s2 the 16 hexadecimal digits of the binary64 bits of the creation and of the expiry ('' for none).
A. Held equal to a model of CataloguePolicy.select (unsigned UTF-8 byte order, substring of the folded bytes, expiry
   absent last in both directions, keyset boundaries), page by page, for every sort and direction, over adversarial
   values (NUL, U+FFFF beside U+10000, adjacent binary64 values, counts beyond 2^53), superseded versions and tombstones.
B. Cost at 1 000, 10 000 and 100 000 artifacts with 1 and 4 versions of each head.
C. Blocks of many small row versions (a delete's tombstones) and the range read of an artifact's receipts.

Run from the repository root inside `nix develop .#chronicle`:
  python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=1500 \
    python3 docs/drafts/20261202-0009-manure-clickhouse-design/02_catalogue.py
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

lab.EXTRA.append(('use_query_condition_cache', '0'))  # a repeated statement is not answered from the condition cache
rng = random.Random(20261202)
admin = lab.Conn()
print(f"server {admin.ok('default', 'SELECT version() AS v FORMAT JSONEachRow').one()['v']} load {lab.load()}")


def esc(value):  # Parameter.encode of shared/clickhouse-runtime (ClickHouseClient.scala)
    return value.replace('\\', '\\\\').replace('\n', '\\n').replace('\t', '\\t').replace('\r', '\\r').replace('\0', '\\0')


def bits(value): return '%016x' % struct.unpack('>Q', struct.pack('>d', value))[0]
def fold(value): return value.casefold()  # stands for Exact.matching: the statement sees its bytes only
def u8(value): return value.encode('utf-8')


SORTS = ['name', 'created', 'expires', 'total', 'count', 'visibility', 'state', 'kind', 'creator']
COLUMN = {'name': 'a1[1]', 'created': 's1', 'expires': 's2', 'total': 'n1', 'count': 'n2', 'visibility': 'a1[2]', 'state': 'a1[3]', 'kind': 'a1[4]', 'creator': 'a1[5]'}


def head_row(a):
    return dict(kind='manure.artifact', key=a['id'], body='{"lastActivity":"..."}',
                a1=[a['name'], a['visibility'], a['state'], a['kind'], a['creator'], a['hostname'] or '', a['project'] or '', str(a['reserved'])] + a['tags'],
                a2=[fold(a['name']), fold(a['hostname'] or ''), fold(a['project'] or '')] + [fold(tag) for tag in a['tags']],
                n1=a['total'], n2=a['count'], s1=bits(a['created']), s2=bits(a['expires']) if a['expires'] is not None else '')


def page_statement(q, boundary):
    """The page of CatalogueSql.page over the table expression `heads`; returns (text, parameters)."""
    column, asc = COLUMN[q['sort']], q['direction'] == 'asc'
    op, order = ('>' if asc else '<'), ('ASC' if asc else 'DESC')
    where, params = [], []
    if not q.get('expired'):
        where.append("(s2 = '' OR s2 > {now:String})"); params.append(('now', bits(q['now'])))
    for name, position in (('visibility', 2), ('state', 3), ('hostname', 6), ('project', 7)):
        if q.get(name) is not None:
            where.append(f"a1[{position}] = {{{name}:String}}"); params.append((name, esc(q[name])))
    for index, tag in enumerate(q.get('tags', [])):
        where.append(f"has(arraySlice(a1, 9), {{tag_{index}:String}})"); params.append((f'tag_{index}', esc(tag)))
    if q.get('query'):
        where.append("(arrayExists(x -> position(x, {needle:String}) > 0, a2) OR position(key, {needle:String}) > 0)"); params.append(('needle', esc(fold(q['query']))))
    if boundary is not None:
        value, key = boundary
        params.append(('after', key))
        if q['sort'] == 'expires' and value is None:
            where.append(f"(s2 = '' AND key {op} {{after:String}})")
        else:
            kind = 'Int64' if q['sort'] in ('total', 'count') else 'String'
            params.append(('bound', str(value) if kind == 'Int64' else esc(value)))
            comparison = f"({column} {op} {{bound:{kind}}} OR ({column} = {{bound:{kind}}} AND key {op} {{after:String}}))"
            where.append(f"(s2 = '' OR (s2 != '' AND {comparison}))" if q['sort'] == 'expires' else comparison)
    last = "(s2 = '') ASC, " if q['sort'] == 'expires' else ''
    text = (f"SELECT key, a1, n1, n2, s1, s2 FROM heads{' WHERE ' + ' AND '.join(where) if where else ''} "
            f"ORDER BY {last}{column} {order}, key {order} LIMIT {{fetch:UInt64}}")
    return text, params + [('fetch', str(q['limit'] + 1))]


def run_select(db, text, params, head, tables=(('heads', 'manure.artifact', ''),)):
    statement, table_params = lab.snapshot_select(text, list(tables))
    deadline = int(time.time() * 1000) + 600000
    return admin.ok(db, statement, parameters=table_params + [('snapshot_head', str(head)), ('snapshot_deadline', str(deadline))] + params).rows()


def model(artifacts, q):
    """CataloguePolicy.select without the boundary: the whole order."""
    def key_of(a):
        return {'name': u8(a['name']), 'created': a['created'], 'expires': a['expires'], 'total': a['total'], 'count': a['count'],
                'visibility': u8(a['visibility']), 'state': u8(a['state']), 'kind': u8(a['kind']), 'creator': u8(a['creator'])}[q['sort']]
    needle = u8(fold(q['query'])) if q.get('query') else None
    def keep(a):
        return ((q.get('expired') or a['expires'] is None or not q['now'] >= a['expires'])
                and (q.get('visibility') is None or a['visibility'] == q['visibility']) and (q.get('state') is None or a['state'] == q['state'])
                and all(tag in a['tags'] for tag in q.get('tags', []))
                and (q.get('hostname') is None or a['hostname'] == q['hostname']) and (q.get('project') is None or a['project'] == q['project'])
                and (needle is None or any(needle in u8(fold(v)) for v in [a['name'], a['id']] + a['tags'] + [x for x in (a['hostname'], a['project']) if x is not None])))
    kept = [a for a in artifacts if keep(a)]
    reverse = q['direction'] == 'desc'
    present = sorted([a for a in kept if key_of(a) is not None], key=lambda a: (key_of(a), u8(a['id'])), reverse=reverse)
    absent = sorted([a for a in kept if key_of(a) is None], key=lambda a: u8(a['id']), reverse=reverse)
    return [a['id'] for a in present + absent]


def boundary_of(row, sort):
    value = {'name': row['a1'][0], 'created': row['s1'], 'expires': row['s2'] or None, 'total': int(row['n1']), 'count': int(row['n2']),
             'visibility': row['a1'][1], 'state': row['a1'][2], 'kind': row['a1'][3], 'creator': row['a1'][4]}[sort]
    return (value, row['key'])


def walk(db, head, q):
    ids, boundary, pages = [], None, 0
    while True:
        text, params = page_statement(q, boundary)
        rows = run_select(db, text, params, head)
        page = rows[:q['limit']]
        ids += [row['key'] for row in page]; pages += 1
        if len(rows) <= q['limit']: return ids, pages
        boundary = boundary_of(page[-1], q['sort'])


# -- A: held equal to the model --------------------------------------------------------------------------------------
print('\nA. the page statement against a model of CataloguePolicy.select')
NAMES = ['a', 'A', 'ab', 'abc', 'a\u0000b', 'a\u0000', '\u0000', 'Z', 'z', '\u00e4', '\u00c4', 'e\u0301', '\u00e9', '\u99ac', '\uffff', '\U00010000', '\U0001f600', 'stra\u00dfe', 'STRASSE', 'report 2026', 'Report\t2026', "o'k", 'back\\slash', '%', '_']
TAGS = ['red', 'Red', 'r\u0000d', '\u99ac', 'x' * 128, '\U0001f600']
CREATORS = ['owner\u0000\u99ac', 'other', 'OTHER', '\uffff', '\U00010000']
base = 1764633600.0
times = [base, math.nextafter(base, math.inf), math.nextafter(base, 0.0), base + 0.5, base + 1e6, 1.0, 4294967296.5]
counts = [0, 1, 2 ** 53, 2 ** 53 + 1, 2 ** 53 + 2, 9007199254740993, 2 ** 62]
artifacts = []
for index in range(420):
    artifacts.append(dict(id=uuid.UUID(int=rng.getrandbits(128)).hex, name=rng.choice(NAMES) + (rng.choice(NAMES) if rng.random() < 0.5 else ''),
                          visibility=rng.choice(['internal', 'external', 'public']), state=rng.choice(['uploading', 'publishing', 'ready']), kind=rng.choice(['file', 'dir']),
                          creator=rng.choice(CREATORS), hostname=rng.choice([None, 'Host-A', 'host-a', 'h\u0000st']), project=rng.choice([None, '/srv/Projekt', '/srv/\u99ac']),
                          tags=rng.sample(TAGS, rng.randrange(0, 4)), created=rng.choice(times), expires=rng.choice([None, None] + times),
                          total=rng.choice(counts), count=rng.choice(counts), reserved=rng.choice(counts[:5])))
db = lab.fresh_database(admin, 'ponygirls_md_c_')
lab.create_engine_tables(admin, db)
writer = lab.register(admin, db)
stamp = lab.now(admin, db)
garbage = [dict(a, name='superseded', created=1.0, expires=2.0, total=7, tags=['old']) for a in artifacts]
gone = [dict(a, id=uuid.UUID(int=rng.getrandbits(128)).hex) for a in artifacts[:60]]
lab.bulk(admin, db, writer, 1, 0, stamp, [head_row(a) for a in garbage + gone])
lab.bulk(admin, db, writer, 2, 1, stamp, [head_row(a) for a in artifacts] + [dict(kind='manure.artifact', key=a['id'], deleted=1) for a in gone])
lab.bulk(admin, db, writer, 3, 2, stamp, [head_row(dict(a, name='written after the head')) for a in artifacts[:50]])
head, now = 2, base + 0.25
FILTERS = [dict(expired=True), dict(), dict(visibility='external'), dict(state='ready', expired=True), dict(tags=['red']), dict(tags=['r\u0000d', '\u99ac'], expired=True),
           dict(hostname='h\u0000st', expired=True), dict(project='/srv/\u99ac'), dict(query='A', expired=True), dict(query='\u0000', expired=True), dict(query='STRASSE', expired=True),
           dict(query='\U0001f600'), dict(query='\\', expired=True), dict(query='%', expired=True), dict(query=artifacts[7]['id'][5:20], expired=True), dict(query='\u99ac', state='ready')]
cases = statements = wrong = 0
for sort in SORTS:
    for direction in ('asc', 'desc'):
        for filters in FILTERS:
            for limit in (7, 200):
                q = dict(filters, sort=sort, direction=direction, limit=limit, now=now)
                got, pages = walk(db, head, q)
                expected = model(artifacts, q)
                cases += 1; statements += pages
                if got != expected:
                    wrong += 1
                    if wrong <= 5: print(f'  DIFFERS: {q} got {len(got)} expected {len(expected)} first difference at {next((i for i, (x, y) in enumerate(zip(got, expected)) if x != y), None)}')
print(f'  {cases} walks ({len(SORTS)} sorts, 2 directions, {len(FILTERS)} filters, limits 7 and 200) over {len(artifacts)} artifacts at head {head}, {statements} statements: {wrong} differ from the model')
usage = run_select(db, "SELECT sum(toInt64(a1[8])) AS reserved, countIf(a1[3] IN ('uploading', 'publishing')) AS open, countIf(a1[3] IN ('uploading', 'publishing') AND a1[5] = {user:String}) AS mine FROM heads",
                   [('user', esc('owner\u0000\u99ac'))], head)[0]
expected_usage = (sum(a['reserved'] for a in artifacts), sum(a['state'] != 'ready' for a in artifacts), sum(a['state'] != 'ready' and a['creator'] == 'owner\u0000\u99ac' for a in artifacts))
print(f"  admission sums in one statement: {usage} against the model {expected_usage}: {'equal' if (int(usage['reserved']), int(usage['open']), int(usage['mine'])) == expected_usage else 'DIFFER'}")
for creator in ['owner\u0000\u99ac', 'owner', '\U00010000', 'nobody']:
    found = run_select(db, "SELECT count() AS n FROM (SELECT 1 FROM heads WHERE a1[5] = {user:String} LIMIT 1)", [('user', esc(creator))], head)[0]['n']
    print(f'  a creator {creator!r} owns an artifact: statement {int(found) == 1}, model {any(a["creator"] == creator for a in artifacts)}')
lab.drop_database(admin, db)

# -- B: cost ---------------------------------------------------------------------------------------------------------
print(f'\nB. cost of the statements by the number of artifacts and of versions of each head; load {lab.load()}')


def median(action, runs=7):
    samples = []
    for _ in range(runs):
        start = time.perf_counter(); result = action(); samples.append((time.perf_counter() - start) * 1000)
    return statistics.median(samples), max(samples), result


def plain(index, version):
    name = f'artifact {index:07d} report of the host and a longer name to make it usual'
    return dict(id='%032x' % (index * 7919 + 1), name=name, visibility=('internal', 'external', 'public')[index % 3], state='ready' if index % 50 else 'uploading', kind='dir',
                creator=f'user-{index % 40}', hostname=f'host-{index % 97}', project=f'/home/user-{index % 40}/project-{index % 13}', tags=[f'tag-{index % 11}', f'team-{index % 5}'],
                created=base + index + version, expires=None if index % 4 else base + 86400 + index, total=1000 * index, count=index % 500, reserved=1000 * index)


for count, versions in [(1000, 1), (1000, 4), (10000, 1), (10000, 4), (100000, 1), (100000, 4)]:
    db = lab.fresh_database(admin, 'ponygirls_md_b_')
    lab.create_engine_tables(admin, db)
    writer = lab.register(admin, db)
    slot = 0
    for version in range(versions):
        for start in range(0, count, 50000):
            stamp = lab.now(admin, db)
            lab.bulk(admin, db, writer, slot + 1, slot, stamp, [dict(head_row(plain(i, version)), body='x' * 420) for i in range(start, min(count, start + 50000))])
            slot += 1
    parts = admin.ok('default', f"SELECT count() AS n, sum(rows) AS r, sum(bytes_on_disk) AS b FROM system.parts WHERE database = '{db}' AND table = 'control' AND active FORMAT JSONEachRow").one()
    q = dict(sort='name', direction='asc', limit=200, now=base, expired=True)
    first = median(lambda: run_select(db, *page_statement(q, None), slot))
    middle = boundary_of(first[2][100], 'name') if count == 1000 else ('artifact %07d' % (count // 2), 'f' * 32)
    deep = median(lambda: run_select(db, *page_statement(q, middle), slot))
    recent = median(lambda: run_select(db, *page_statement(dict(sort='created', direction='desc', limit=200, now=base + 86400 + count / 2), None), slot))
    needle = median(lambda: run_select(db, *page_statement(dict(q, query=f'{count - 3:07d} REPORT'), None), slot))
    tagged = median(lambda: run_select(db, *page_statement(dict(q, tags=['tag-3', 'team-2'], visibility='external'), None), slot))
    sums = median(lambda: run_select(db, "SELECT sum(toInt64(a1[8])) AS reserved, countIf(a1[3] IN ('uploading', 'publishing')) AS open, countIf(a1[3] IN ('uploading', 'publishing') AND a1[5] = {user:String}) AS mine FROM heads", [('user', 'user-7')], slot))
    creator = median(lambda: run_select(db, "SELECT count() AS n FROM (SELECT 1 FROM heads WHERE a1[5] = {user:String} LIMIT 1)", [('user', 'nobody')], slot))
    listing = median(lambda: admin.ok(db, lab.range_read(), settings=lab.POINT, parameters=[('kind', 'manure.artifact'), ('prefix', ''), ('head', str(slot)), ('deadline', str(int(time.time() * 1000) + 600000)), ('limit', '1000')]).rows())
    print(f"  {count} artifacts x {versions} versions ({parts['r']} rows, {parts['n']} parts, {int(parts['b']) / 1048576:.1f} MiB): first page by name {first[0]:.0f} ms (max {first[1]:.0f}, {len(first[2])} rows), "
          f"a page from the middle {deep[0]:.0f} ms ({len(deep[2])} rows), newest unexpired {recent[0]:.0f} ms, a literal query {needle[0]:.0f} ms ({len(needle[2])} rows), two tags and a visibility {tagged[0]:.0f} ms ({len(tagged[2])} rows), "
          f"admission sums {sums[0]:.0f} ms (open {sums[2][0]['open']}), creator check {creator[0]:.0f} ms, the engine's range read of 1000 heads {listing[0]:.0f} ms; load {lab.load()[0]}")
    lab.drop_database(admin, db)

# -- C: large blocks and an artifact's receipts ------------------------------------------------------------------------
print(f'\nC. blocks of many small row versions, and the receipts of one artifact; load {lab.load()}')
db = lab.fresh_database(admin, 'ponygirls_md_r_')
lab.create_engine_tables(admin, db)
writer = lab.register(admin, db)
artifact = 'ab' * 16
slot = 0
for label, number in [('12 000 receipts of one artifact', 12000), ('their 12 000 tombstones (the unit that marks it ready)', 12000), ('45 000 tombstones (a delete at the default limits)', 45000)]:
    deleted = 0 if slot == 0 else 1
    changes = [dict(kind='manure.receipt' if number == 12000 else 'manure.content-of', key=f'{artifact}/{i // 12:064x}/{(i % 12) * 1048576:020d}',
                    body='' if deleted else '{"path":"dir/file-%d","offset":%d,"length":1048576,"sha256":"%s"}' % (i // 12, (i % 12) * 1048576, 'c' * 64), deleted=deleted) for i in range(number)]
    stamp = lab.now(admin, db)
    payload = lab.block(slot + 1, slot, uuid.uuid4().hex, writer, stamp, lab.FOREVER, changes)
    start = time.perf_counter()
    answer = admin.run(db, lab.COMMIT, lab.commit_settings(slot + 1), rows=payload, seconds=120)
    spent = (time.perf_counter() - start) * 1000
    assert answer.acknowledged(), answer.told()
    slot += 1
    print(f'  the commit INSERT of {label}: {spent:.0f} ms, the body {len(payload) / 1048576:.1f} MiB')
    if slot == 1:
        deadline = str(int(time.time() * 1000) + 600000)
        one = median(lambda: admin.ok(db, lab.range_read(), settings=lab.POINT, parameters=[('kind', 'manure.receipt'), ('prefix', f'{artifact}/{5:064x}/'), ('head', '1'), ('deadline', deadline), ('limit', '100000')]).rows())
        whole = median(lambda: admin.ok(db, lab.range_read(), settings=lab.POINT, parameters=[('kind', 'manure.receipt'), ('prefix', f'{artifact}/'), ('head', '1'), ('deadline', deadline), ('limit', '100000')]).rows())
        keys = median(lambda: run_select(db, "SELECT key FROM receipts ORDER BY key", [], 1, tables=(('receipts', 'manure.receipt', f'{artifact}/'),)))
        print(f'  the receipts of one file (range read): {one[0]:.0f} ms, {len(one[2])} rows; of the whole artifact: {whole[0]:.0f} ms, {len(whole[2])} rows; their keys alone by a statement: {keys[0]:.0f} ms, {len(keys[2])} rows')
lab.drop_database(admin, db)
print(f'\nload at the end {lab.load()}')
