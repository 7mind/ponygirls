#!/usr/bin/env python3
"""Experiment 01 of docs/drafts/20261202-0055-blabber-clickhouse-design.md (not production code).

What Blabber's hot reads and its batched acknowledgements cost on the engine's `control` table, in the layout of the
design's section 2, at sizes that can be generated here. The statements are the engine's (shared/clickhouse-runtime,
Units.scala), as lab.py of the Chronicle design copied them, plus the several-reads statement (`Statements.all`) and the
reverse range, copied here. The store is filled by the server (INSERT ... SELECT FROM numbers) and merged into one part.

  A. versions: a participant's rows after V acknowledgements that nothing collected. One kind with the whole row in the
     body (`b.full`, the naive mapping) against two kinds: the description (`b.part`) and the acknowledged state in
     typed columns with an empty body (`b.seen`). A point read, the room's range (64 participants), 64 keys in one statement.
  B. a pull's reading unit: the opening read, one statement for its three rows, a forward range above the cursor.
  C. the unit that writes N acknowledgements: opening read, one statement for the N participants' rows and their
     rooms, one block of N rows and a header, the read-back. Participants of one room (adjacent keys) and of N rooms.
  D. a room of 100 000 messages: ranges forward above a cursor, backwards from the top with a limit (plain keys and
     keys with a bucket of 1 024 sequences), a statement over the room's typed columns (retention's scan, an unread count).

Usage (repository root, inside `nix develop .#chronicle`):
  python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=1500 \
    python3 docs/drafts/20261202-0055-blabber-clickhouse-design/01_reads_and_ack_batches.py
"""
import json, os, random, statistics, sys, time, uuid
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '20261201-1717-chronicle-clickhouse-design'))
import lab

sys.stdout.reconfigure(line_buffering=True)
lab.EXTRA.append(('use_query_condition_cache', '0'))   # a repeated statement must not be served from the condition cache
random.seed(1)
conn = lab.Conn(timeout=1800)
db = lab.fresh_database(conn, 'ponygirls_bd_')
print(f'server {conn.ok("default", "SELECT version()").text().strip()} database {db} cores {os.cpu_count()} load {lab.load()}')
lab.create_engine_tables(conn, db)
writer = lab.register(conn, db)

ROOMS, PER_ROOM, BG_VERSIONS = 200, 64, 300
SWEEP = [1, 1000, 7000, 20000]          # versions of each participant's acknowledged state in the rooms v<V>
FULL = [1, 1000, 7000]                  # the same for the naive kind (a body of 450 bytes a version)
BIG, BUCKET = 100000, 1024
HEAD = max(SWEEP) + 1

def fill(label, kind, key, n, seq='1', body="''", s1="''", n1='0', n2='0', t1='0', a1='[]', a2='[]'):
    start = time.perf_counter()
    conn.ok(db, f"""INSERT INTO control SELECT {seq} AS seq, '{kind}' AS kind, {key} AS key, 0 AS deleted, {body} AS body, {s1} AS s1, '' AS s2,
        toInt64({n1}) AS n1, toInt64({n2}) AS n2, fromUnixTimestamp64Micro(toInt64({t1})) AS t1, CAST({a1}, 'Array(String)') AS a1, CAST({a2}, 'Array(String)') AS a2,
        'fill' AS commit_id, 0 AS prev, 0 AS void, '{writer}' AS writer, now64(3) AS issued_at, fromUnixTimestamp64Milli(toInt64({lab.FOREVER})) AS valid_until
        FROM numbers({n})""", seconds=1700)
    print(f'  filled {label}: {n} rows in {time.perf_counter() - start:.1f} s')

def pkey(room, slot): return f"concat({room}, '/u', leftPad(toString(intDiv({slot}, 8)), 2, '0'), '/pi:s', leftPad(toString({slot}), 3, '0'))"
def py_pkey(room, slot): return f'{room}/u{slot // 8:02d}/pi:s{slot:03d}'
bg_room = "concat('r', leftPad(toString(intDiv(number, {per}) % {rooms}), 4, '0'))"
print(f'fill; load {lab.load()}')
fill('rooms', 'b.room', "concat('r', leftPad(toString(number), 4, '0'))", ROOMS, body="concat('{\"topic\":\"', randomPrintableASCII(120), '\"}')", n1='2000')
room = bg_room.format(per=PER_ROOM, rooms=ROOMS)
fill('descriptions of the background rooms, 3 versions', 'b.part', pkey(room, f'number % {PER_ROOM}'), ROOMS * PER_ROOM * 3,
     seq=f'1 + intDiv(number, {ROOMS * PER_ROOM})', body='randomPrintableASCII(450)', n1=f'number % {ROOMS * PER_ROOM}', n2='1')
fill(f'acknowledged states of the background rooms, {BG_VERSIONS} versions', 'b.seen', pkey(room, f'number % {PER_ROOM}'), ROOMS * PER_ROOM * BG_VERSIONS,
     seq=f'1 + intDiv(number, {ROOMS * PER_ROOM})', s1="'idle'", n1='number % 2000', t1='1800000000000000 + number')
for versions in SWEEP:
    name = f"'v{versions:05d}'"
    fill(f'room v{versions:05d}', 'b.room', name, 1, body="'{}'", n1='2000')
    fill(f'descriptions of v{versions:05d}', 'b.part', pkey(name, f'number % {PER_ROOM}'), PER_ROOM, body='randomPrintableASCII(450)', n1='1000000 + number', n2='1')
    fill(f'acknowledged states of v{versions:05d}', 'b.seen', pkey(name, f'number % {PER_ROOM}'), PER_ROOM * versions,
         seq=f'1 + intDiv(number, {PER_ROOM})', s1="'idle'", n1='number % 2000', t1='1800000000000000 + number')
    if versions in FULL:
        fill(f'whole rows of v{versions:05d} (naive kind)', 'b.full', pkey(name, f'number % {PER_ROOM}'), PER_ROOM * versions,
             seq=f'1 + intDiv(number, {PER_ROOM})', body='randomPrintableASCII(450)', s1="'idle'", n1='number % 2000', t1='1800000000000000 + number')
MESSAGE = dict(body='randomPrintableASCII(300)', s1="concat('u', leftPad(toString(number % 8), 2, '0'))", n1='number % 64', t1='1800000000000000 + number * 1000000',
               a1="if(number % 20 = 0, [toString(number % 61)], [])", a2="if(number % 20 = 0, [concat('u', leftPad(toString(number % 7), 2, '0'))], [])")
fill('messages of 100 background rooms, 2 000 each', 'b.msg', "concat('r', leftPad(toString(intDiv(number, 2000)), 4, '0'), '/', leftPad(toString(1 + number % 2000), 10, '0'))",
     200000, n2='1 + number % 2000', **MESSAGE)
conn.ok(db, f"INSERT INTO control SELECT 1, 'b.room', 'big', 0, '{{}}', '', '', {BIG}, 0, fromUnixTimestamp64Micro(toInt64(0)), [], [], 'fill', 0, 0, '{writer}', now64(3), fromUnixTimestamp64Milli(toInt64({lab.FOREVER}))")
fill('messages of the room big, plain keys', 'b.msg', "concat('big/', leftPad(toString(1 + number), 10, '0'))", BIG, n2='1 + number', **MESSAGE)
fill('messages of the room big, keys with a bucket', 'b.msgb', f"concat('big/', leftPad(toString(intDiv(1 + number, {BUCKET})), 7, '0'), '/', leftPad(toString(1 + number), 10, '0'))",
     BIG, n2='1 + number', **MESSAGE)
stamp = lab.now(conn, db)
lab.bulk(conn, db, writer, HEAD, HEAD - 1, stamp, [])
start = time.perf_counter(); conn.ok(db, 'OPTIMIZE TABLE control FINAL', seconds=1700)
parts = conn.ok('default', f"SELECT count() AS parts, sum(rows) AS rows, sum(bytes_on_disk) AS bytes, sum(data_uncompressed_bytes) AS raw FROM system.parts WHERE database = '{db}' AND table = 'control' AND active FORMAT JSONEachRow").one()
print(f'  merged in {time.perf_counter() - start:.1f} s: {parts["rows"]} rows, {parts["parts"]} part(s), {int(parts["bytes"]) / 1048576:.0f} MiB on disk, {int(parts["raw"]) / 1048576:.0f} MiB uncompressed')
kinds = conn.ok(db, "SELECT kind, count() AS rows, uniqExact(key) AS keys FROM control GROUP BY kind ORDER BY kind FORMAT JSONEachRow").rows()
print('  ' + '; '.join(f'{k["kind"]}: {k["rows"]} rows of {k["keys"]} keys' for k in kinds))

head = HEAD
def snap(): return [('head', str(head)), ('deadline', str(lab.now(conn, db) + 600000))]
def timed(text, settings=(), parameters=(), rows=None):
    begin = time.perf_counter()
    answer = conn.run(db, text, settings=list(settings), parameters=list(parameters), rows=rows, seconds=120)
    elapsed = (time.perf_counter() - begin) * 1000
    assert answer.acknowledged(), (answer.told(), answer.text()[:500], text[:300])
    summary = json.loads(answer.headers.get('x-clickhouse-summary', '{}'))
    return elapsed, int(summary.get('read_rows', 0)), answer
def stat(samples): return f'p50 {statistics.median(samples):.1f} ms, p90 {sorted(samples)[min(len(samples) - 1, int(0.9 * len(samples)))]:.1f} ms (n={len(samples)})'

def range_text(reverse, beyond):
    direction = 'DESC' if reverse else 'ASC'
    keys = "startsWith(key, {prefix:String})" + ((" AND key < {beyond:String}" if reverse else " AND key > {beyond:String}") if beyond else '')
    committed = f"SELECT {lab.VERSION} FROM control WHERE kind = {{kind:String}} AND {keys} AND seq <= {{head:UInt64}} AND {lab.ALIVE}"
    return (f"SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM (SELECT * FROM ({committed}) ORDER BY key {direction}, seq DESC LIMIT 1 BY key) "
            f"WHERE deleted = 0 ORDER BY key {direction} LIMIT {{limit:UInt64}} FORMAT JSONEachRow")
def ranged(kind, prefix, limit, reverse=False, beyond=None):
    parameters = [('kind', kind), ('prefix', prefix), ('limit', str(limit))] + ([('beyond', beyond)] if beyond else []) + snap()
    return timed(range_text(reverse, beyond), parameters=parameters)   # the engine sends a range with no thread setting

def all_text(keys):
    """Statements.all for keys alone: one pass, the newest version of each (kind, key) at the head, one row of arrays."""
    kinds = sorted({kind for kind, _ in keys}); number = {kind: index for index, kind in enumerate(kinds)}
    asked = ', '.join(f'({{k{number[kind]}:String}}, {{v{index}:String}})' for index, (kind, _) in enumerate(keys))
    weight = ("arraySum(arrayMap(r -> 512 + length(r.1) + length(r.2) + length(r.3) + length(r.4) + length(r.5) + "
              "arraySum(arrayMap(item -> 8 + length(item), r.9)) + arraySum(arrayMap(item -> 8 + length(item), r.10)), found))")
    columns = ['kinds', 'keys', 'bodies', 's1s', 's2s', 'n1s', 'n2s', 't1s', 'a1s', 'a2s']
    text = (f"SELECT weight, {', '.join(f'arrayMap(r -> r.{i + 1}, kept) AS {name}' for i, name in enumerate(columns))} "
            f"FROM (SELECT weight, arrayFilter(r -> weight <= {{most:UInt64}}, found) AS kept FROM (SELECT found, {weight} AS weight FROM ("
            f"SELECT arrayConcat(groupArrayIf(row, (kind, key) IN ({asked}))) AS found FROM ("
            "SELECT kind, key, (toString(kind), key, newest.2, newest.3, newest.4, newest.5, newest.6, newest.7, newest.8, newest.9) AS row FROM ("
            "SELECT kind, key, argMax((deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1), a1, a2), seq) AS newest FROM control "
            f"WHERE ((kind, key) IN ({asked})) AND seq <= {{head:UInt64}} AND {lab.ALIVE} GROUP BY kind, key) WHERE newest.1 = 0)))) FORMAT JSONEachRow")
    parameters = [(f'k{number[kind]}', kind) for kind in kinds] + [(f'v{index}', key) for index, (_, key) in enumerate(keys)] + [('most', str(10 * 1048576))]
    return text, parameters
def several(keys):
    text, parameters = all_text(keys)
    elapsed, read, answer = timed(text, settings=lab.POINT, parameters=parameters + snap())
    assert len(answer.one()['keys']) == len(keys), (len(answer.one()['keys']), len(keys))
    return elapsed, read
def point(kind, key): return timed(lab.POINT_READ, settings=lab.POINT, parameters=[('kind', kind), ('key', key)] + snap())

print(f'\nA. a participant after V acknowledgements that nothing collected; load {lab.load()}')
for kind, sweep in (('b.full', FULL), ('b.seen', SWEEP)):
    for versions in sweep:
        room_ = f'v{versions:05d}'
        points = [point(kind, py_pkey(room_, slot)) for slot in random.sample(range(PER_ROOM), 20)]
        ranges = [ranged(kind, room_ + '/', 1000) for _ in range(5)]
        alls = [several([(kind, py_pkey(room_, slot)) for slot in range(PER_ROOM)]) for _ in range(5)]
        print(f'  {kind} V={versions}: point read {stat([p[0] for p in points])}, rows read {points[0][1]}; the room\'s range {stat([r[0] for r in ranges])}, rows read {ranges[0][1]}; '
              f'64 keys in one statement {stat([a[0] for a in alls])}, rows read {alls[0][1]}')

print(f'\nB. a pull\'s reading unit in a background room (description, acknowledged state, room; then the messages above the cursor); load {lab.load()}')
whole, opening, three, above = [], [], [], []
for _ in range(30):
    room_ = f'r{random.randrange(100):04d}'; key = py_pkey(room_, random.randrange(PER_ROOM)); begin = time.perf_counter()
    o = timed(lab.HEAD_AND_STAMP, settings=lab.POINT)
    t = several([('b.part', key), ('b.seen', key), ('b.room', room_)])
    a = ranged('b.msg', room_ + '/', 51, beyond=f'{room_}/{1990:010d}')
    whole.append((time.perf_counter() - begin) * 1000); opening.append(o[0]); three.append(t[0]); above.append(a[0])
print(f'  the unit: {stat(whole)}; opening read {stat(opening)}; three rows in one statement {stat(three)}; ten messages above the cursor {stat(above)}, rows read {a[1]}')

print(f'\nC. the unit that writes N acknowledgements; load {lab.load()}')
def ack_unit(keys, rooms):
    global head
    begin = time.perf_counter()
    opened = timed(lab.HEAD_AND_STAMP, settings=lab.POINT); now_ = int(opened[2].one()['stamp']); assert int(opened[2].one()['head']) == head
    read = several([('b.part', key) for key in keys] + [('b.seen', key) for key in keys] + [('b.room', room_) for room_ in rooms])
    slot = head + 1
    changes = [dict(kind='b.seen', key=key, s1='idle', n1=2000, t1=now_ * 1000) for key in keys]
    sent = timed(lab.COMMIT, settings=lab.commit_settings(slot), rows=lab.block(slot, head, uuid.uuid4().hex, writer, now_, lab.FOREVER, changes))
    back = timed(lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(slot))]); assert len(back[2].one()['holders']) == 1
    head = slot
    return (time.perf_counter() - begin) * 1000, opened[0], read[0], sent[0], back[0], read[1]
for label, sizes in (('one room after another (adjacent keys)', [1, 8, 32, 64, 128, 256]), ('each of another room', [8, 32, 64, 128])):
    for n in sizes:
        runs = []
        for _ in range(12):
            if label.startswith('one'):
                first = random.randrange(ROOMS - 4); slots = [(f'r{first + index // PER_ROOM:04d}', index % PER_ROOM) for index in range(n)]
                if n < PER_ROOM: offset = random.randrange(PER_ROOM - n + 1); slots = [(room_, slot + offset) for room_, slot in slots]
            else: slots = [(f'r{room_:04d}', random.randrange(PER_ROOM)) for room_ in random.sample(range(ROOMS), n)]
            runs.append(ack_unit([py_pkey(room_, slot) for room_, slot in slots], sorted({room_ for room_, _ in slots})))
        total = statistics.median(r[0] for r in runs)
        print(f'  N={n}, {label}: unit {stat([r[0] for r in runs])}; opening {statistics.median(r[1] for r in runs):.1f}, reads {statistics.median(r[2] for r in runs):.1f} '
              f'(rows read {runs[-1][5]}), block {statistics.median(r[3] for r in runs):.1f}, read-back {statistics.median(r[4] for r in runs):.1f} ms; {n / total * 1000:.0f} acknowledgements a second')

print(f'\nD. a room of {BIG} messages; load {lab.load()}')
def bkey(seq): return f'big/{seq // BUCKET:07d}/{seq:010d}'
near = [ranged('b.msg', 'big/', 51, beyond=f'big/{BIG - random.randrange(5, 40):010d}') for _ in range(10)]
print(f'  forward above a cursor near the head, plain keys, limit 51: {stat([r[0] for r in near])}, rows read {near[0][1]}')
far = [ranged('b.msg', 'big/', 256, beyond=f'big/{BIG - 5000 - index:010d}') for index in range(5)]
print(f'  forward above a cursor 5 000 behind, a page of 256: {stat([r[0] for r in far])}, rows read {far[0][1]}')
top = [ranged('b.msg', 'big/', 100, reverse=True) for _ in range(5)]
print(f'  backwards from the top, plain keys, limit 100 (history, newest): {stat([r[0] for r in top])}, rows read {top[0][1]}')
below = [ranged('b.msg', 'big/', 100, reverse=True, beyond=f'big/{50000 - index:010d}') for index in range(5)]
print(f'  backwards below sequence 50 000, plain keys, limit 100 (history, before): {stat([r[0] for r in below])}, rows read {below[0][1]}')
bucket = [ranged('b.msgb', f'big/{BIG // BUCKET:07d}/', 100, reverse=True) for _ in range(5)]
print(f'  backwards inside the top bucket ({BIG % BUCKET + 1} messages), limit 100: {stat([r[0] for r in bucket])}, rows read {bucket[0][1]}')
second = [ranged('b.msgb', f'big/{BIG // BUCKET - 1 - index:07d}/', 100, reverse=True) for index in range(5)]
print(f'  backwards inside a full bucket ({BUCKET} messages), limit 100: {stat([r[0] for r in second])}, rows read {second[0][1]}')
one = [point('b.msg', f'big/{random.randrange(1, BIG):010d}') for _ in range(20)]
print(f'  one message by its key: {stat([r[0] for r in one])}, rows read {one[0][1]}')
def select(text, tables, extra=(), threads=None):
    statement, parameters = lab.snapshot_select(text, tables)
    settings = [('readonly', '2')] + ([('max_threads', str(threads))] if threads else [])
    return timed(statement, settings=settings, parameters=parameters + [('snapshot_head', str(head)), ('snapshot_deadline', str(lab.now(conn, db) + 600000))] + list(extra))
for label, tables in (('the whole room, plain keys', [('m', 'b.msg', 'big/')]), ('the whole room, bucket keys', [('m', 'b.msgb', 'big/')]),
                      ('the two newest buckets', [('m', 'b.msgb', f'big/{BIG // BUCKET - 1:07d}/'), ('m2', 'b.msgb', f'big/{BIG // BUCKET:07d}/')])):
    if len(tables) == 1:
        due = [select("SELECT count() AS due, arraySlice(arraySort(groupArray(key)), 1, 256) AS first FROM m WHERE t1 < {cutoff:Int64}", tables, [('cutoff', str(1800000000000000 + (3000 + index) * 1000000))]) for index in range(5)]
        print(f'  retention\'s scan over {label} (typed columns; 3 000 due, 256 returned): {stat([r[0] for r in due])}, rows read {due[0][1]}')
        unread = [select("SELECT count() AS unread FROM m WHERE n2 > {mark:Int64} AND n1 != 7 AND (empty(a1) OR s1 = 'u01' OR has(a2, 'u01'))", tables, [('mark', str(BIG - 900 - index))]) for index in range(5)]
        print(f'  an unread count above a mark 900 behind over {label}: {stat([r[0] for r in unread])}, rows read {unread[0][1]}')
    else:
        unread = [select("SELECT count() AS unread FROM (SELECT * FROM m UNION ALL SELECT * FROM m2) WHERE n2 > {mark:Int64} AND n1 != 7 AND (empty(a1) OR s1 = 'u01' OR has(a2, 'u01'))", tables, [('mark', str(BIG - 900 - index))]) for index in range(5)]
        print(f'  an unread count above a mark 900 behind over {label}: {stat([r[0] for r in unread])}, rows read {unread[0][1]}')
print(f'\nend; load {lab.load()}')
lab.drop_database(conn, db)
