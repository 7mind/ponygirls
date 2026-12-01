#!/usr/bin/env python3
"""Experiment 04: what Chronicle's reads cost at sizes that can be generated here (the design's section 4).

Tables as section 1 lays them out, filled by the server itself (INSERT ... SELECT FROM numbers): 100 owners; a queue
index and a job kind in `control`; messages with their fold (ORDER BY source, stage, position); pieces with their words
under a text index, and vectors of 1024 dimensions without an index (both ORDER BY owner, source, stage, ordinal); raw
segments of 1 MiB. Each query is run 5 or 7 times and the median is given. Every query runs with max_threads = 4 (the
host has 128 cores and the server would take 64 threads for a statement), but where a line names another number.

Usage: 04_sizes.py [scale, default 1.0: 2 000 sessions of 200 messages, 200 000 pieces and vectors]
"""
import json, random, statistics, sys, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
SCALE = float(sys.argv[1]) if len(sys.argv) > 1 else 1.0
OWNERS = 100
SESSIONS = int(2000 * SCALE); MESSAGES = 200
PIECES = int(200000 * SCALE)           # pieces and their vectors: 100 a session
JOBS, OPEN = 50000, 2000
random.seed(4)
admin = lab.Conn(timeout=900)
db = lab.fresh_database(admin, 'ponygirls_cd_s_')
print(f'server {admin.ok("default", "SELECT version()").text().strip()} database {db} scale {SCALE} load {lab.load()}')
def one(text, **kw): return admin.ok(db, text + ' FORMAT JSONEachRow', **kw).one()
def size(table):
    parts = admin.ok('default', f"SELECT count() AS parts, sum(rows) AS rows, sum(bytes_on_disk) AS bytes, sum(data_uncompressed_bytes) AS raw FROM system.parts WHERE database = '{db}' AND table = '{table}' AND active FORMAT JSONEachRow").one()
    return f'{parts["rows"]} rows, {parts["parts"]} parts, {int(parts["bytes"]) / 1048576:.0f} MiB on disk, {int(parts["raw"]) / 1048576:.0f} MiB uncompressed'
def median(text, settings=(), parameters=(), runs=7, body=None):
    times, rows = [], None
    for _ in range(runs):
        start = time.perf_counter()
        sent = list(settings) if any(name == 'max_threads' for name, _ in settings) else [('max_threads', '4')] + list(settings)
        answer = admin.run(db, text + ' FORMAT JSONEachRow', settings=sent, parameters=list(parameters), seconds=120)
        times.append((time.perf_counter() - start) * 1000)
        assert answer.acknowledged(), (answer.told(), answer.text()[:400])
        rows = answer.rows()
    return statistics.median(times), rows
def plan(text, parameters=()):
    text_ = admin.ok(db, 'EXPLAIN indexes = 1 ' + text, parameters=list(parameters)).text()
    return [line.strip() for line in text_.splitlines() if any(word in line for word in ('Name:', 'Granules:', 'Parts:', 'Condition:', 'Search Algorithm'))]

lab.create_engine_tables(admin, db)
WORDS = "arrayStringConcat(arrayMap(i -> concat('w', toString(intDiv(cityHash64(number, i) % 1000000, 1 + cityHash64(i, number) % 997))), range({n})), ' ')"
admin.ok(db, f"""CREATE TABLE messages(source String, stage String, position UInt32, message_id String, value String, fold String, cost UInt32,
    INDEX fold_grams fold TYPE text(tokenizer = ngrams(3))) ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}""")
admin.ok(db, f"""CREATE TABLE pieces(owner String, source String, stage String, ordinal UInt32, value String, words String,
    INDEX words_text words TYPE text(tokenizer = splitByNonAlpha)) ENGINE = MergeTree ORDER BY (owner, source, stage, ordinal) {lab.STAGED_SETTINGS}""")
admin.ok(db, f"""CREATE TABLE vectors_1024(owner String, source String, stage String, ordinal UInt32, embedding Array(Float32),
    CONSTRAINT dimension CHECK length(embedding) = 1024) ENGINE = MergeTree ORDER BY (owner, source, stage, ordinal) {lab.STAGED_SETTINGS}""")
admin.ok(db, f"CREATE TABLE raw(source String, stage String, file UInt32, byte_offset UInt64, content String) ENGINE = MergeTree ORDER BY (source, stage, file, byte_offset) {lab.STAGED_SETTINGS}")

def timed(label, action):
    start = time.perf_counter(); action(); print(f'  filled {label} in {time.perf_counter() - start:.0f} s')
SOURCE = "concat('s', leftPad(toString({expr}), 6, '0'))"
OWNER = "concat('owner-', leftPad(toString(({expr}) % 100), 3, '0'))"
print('fill:')
timed('messages', lambda: admin.ok(db, f"""INSERT INTO messages SELECT {SOURCE.format(expr=f'intDiv(number, {MESSAGES})')}, 'stage-a', number % {MESSAGES}, concat('m', toString(number)),
    concat('{{"text":"', {WORDS.format(n=150)}, '"}}') AS value, lower({WORDS.format(n=150)}) AS fold, length(value) + 12 FROM numbers({SESSIONS * MESSAGES})""", seconds=900))
timed('one session of 10 000 messages', lambda: admin.ok(db, f"""INSERT INTO messages SELECT 'large', 'stage-a', number, concat('m', toString(number)),
    concat('{{"text":"', {WORDS.format(n=150)}, '"}}') AS value, lower({WORDS.format(n=150)}) AS fold, length(value) + 12 FROM numbers(10000)""", seconds=900))
timed('pieces', lambda: admin.ok(db, f"""INSERT INTO pieces SELECT {OWNER.format(expr='intDiv(number, 100)')}, {SOURCE.format(expr='intDiv(number, 100)')}, 'stage-p', number % 100,
    concat('{{"text":"', {WORDS.format(n=80)}, '"}}'), {WORDS.format(n=80)} FROM numbers({PIECES})""", seconds=900))
timed('vectors', lambda: admin.ok(db, f"""INSERT INTO vectors_1024 SELECT {OWNER.format(expr='intDiv(number, 100)')}, {SOURCE.format(expr='intDiv(number, 100)')}, 'stage-v', number % 100,
    arrayMap(i -> toFloat32(toInt32(cityHash64(number, i) % 2001) - 1000) / 1000, range(1024)) FROM numbers({PIECES})""", settings=[('max_insert_threads', '8')], seconds=900))
timed('raw: one file of 64 MiB in segments of 1 MiB', lambda: admin.ok(db, """INSERT INTO raw SELECT 'large', 'stage-a', 0, number * 1048576, concat(repeat(concat(hex(cityHash64(number)), '{"line":"', hex(sipHash128(number)), '"}\\n'), 17476), repeat('x', 1048576 - 17476 * 60 - 1), '\\n') FROM numbers(64)""", seconds=900))
for table in ('messages', 'pieces', 'vectors_1024', 'raw'):
    admin.ok(db, f'OPTIMIZE TABLE {table} FINAL', seconds=900)
    print(f'  {table}: {size(table)}')
# control: a job for each of 50 000 sources, a queue index row for each, of which 2 000 are live (the rest tombstoned and not collected)
writer, stamp = lab.register(admin, db), lab.now(admin, db)
slot = 0
def flush(changes):
    global slot
    for start in range(0, len(changes), 100000):
        slot += 1; lab.bulk(admin, db, writer, slot, slot - 1, stamp, changes[start:start + 100000])
owners = [f'owner-{n:03d}' for n in range(OWNERS)]
flush([dict(kind='user', key=owner, body='{"enabled":true}') for owner in owners] + [dict(kind='target', key=owner, body='p1', n1=1) for owner in owners])
jobs = [(f'{uuid.UUID(int=random.getrandbits(128))}', owners[n % OWNERS], f's{n:06d}') for n in range(JOBS)]
flush([dict(kind='job', key=job, body='{"state":"Complete","attempts":1,"error":null}' + 'j' * 150, s1=owner, s2=source, n1=2) for job, owner, source in jobs])
flush([dict(kind='jobby', key=f'{owner}/{job}', body='{"state":"Complete","attempts":1,"error":null}' + 'j' * 150, s2=source, n1=2) for job, owner, source in jobs])
flush([dict(kind='jobq', key=job, body='', s1=owner, s2='p1', t1=(stamp - index) * 1000, a1=['fresh']) for index, (job, owner, source) in enumerate(jobs)])
flush([dict(kind='jobq', key=job, deleted=1) for job, owner, source in jobs[OPEN:]])
flush([dict(kind='src', key=source, body='{"head":2,"published":"g"}', s1=owner, s2='stage-a', a1=['stage-p'], a2=['stage-v']) for job, owner, source in jobs])
# what a search's scope is read from: for each published source the stages its generation holds, keyed by owner
flush([dict(kind='pub', key=f'{owner}/{source}', body='g', a1=['stage-p'], a2=['stage-v']) for job, owner, source in jobs])
# the same as 16 rows of arrays for each owner (a row for the sources of one bucket)
buckets = {}
for job, owner, source in jobs: buckets.setdefault(f'{owner}/{int(source[1:]) // 100 % 16:02d}', []).append(source)
flush([dict(kind='pubset', key=key, body='', a1=[f'{name}|stage-p' for name in names], a2=[f'{name}|stage-v' for name in names]) for key, names in buckets.items()])
admin.ok(db, 'OPTIMIZE TABLE control FINAL', seconds=900)
print(f'  control: {size("control")}; head {slot}')
HEAD = [('snapshot_head', str(slot)), ('snapshot_deadline', str(stamp + 3600000))]

def select(text, tables, extra=(), settings=(), runs=7):
    statement, parameters = lab.snapshot_select(text, tables)
    return median(statement[:-len(' FORMAT JSONEachRow')], settings=[('readonly', '2')] + list(settings), parameters=parameters + HEAD + list(extra), runs=runs)

print(f'\n1. the claim\'s candidates statement and the page of statuses; load {lab.load()}')
CANDIDATES = "SELECT key, s1 AS owner, t1 FROM q WHERE s2 IN ('p1') AND s1 IN (SELECT key FROM u) ORDER BY t1 ASC, key ASC LIMIT 8"
ms, rows = select(CANDIDATES, [('q', 'jobq', ''), ('u', 'user', '')])
print(f'  candidates over the queue index, {JOBS} keys of which {OPEN} live (tombstones not collected): {ms:.0f} ms')
five = owners[:5]
ms, rows = select("SELECT count() AS total, arraySlice(arraySort(groupArray(key)), 1, 100) AS page FROM j WHERE s1 IN ('" + "', '".join(five) + "')", [('j', 'job', '')])
print(f'  statuses for a reader who may read 5 of 100 owners, jobs keyed by id ({JOBS} keys read): {ms:.0f} ms, total {rows[0]["total"]}')
text = ' UNION ALL '.join(f'SELECT key FROM j{n}' for n in range(5))
ms, rows = select(f"SELECT count() AS total, arraySlice(arraySort(groupArray(key)), 1, 100) AS page FROM ({text})", [(f'j{n}', 'jobby', owner + '/') for n, owner in enumerate(five)])
print(f'  the same over an index kind keyed by owner (5 prefixes, {rows[0]["total"]} keys read): {ms:.0f} ms')
start = time.perf_counter()
for rule in lab.collection_rules(slot): admin.ok(db, 'ALTER TABLE control DELETE WHERE ' + rule, settings=[('mutations_sync', '2')], seconds=600)
print(f'  collection at the head (the two deletes of 3.2): {(time.perf_counter() - start) * 1000:.0f} ms; control: {size("control")}')
ms, rows = select(CANDIDATES, [('q', 'jobq', ''), ('u', 'user', '')])
print(f'  candidates after collection ({OPEN} keys): {ms:.0f} ms')

print(f'\n2. a session read; load {lab.load()}')
SESSION = SESSIONS // 3
PAGE = [('source', f's{SESSION:06d}'), ('stage', 'stage-a')]
ms, rows = median("SELECT sum(cost) AS bytes, count() AS n FROM messages WHERE source = {source:String} AND stage = {stage:String} AND position >= 50 AND position < 150", parameters=PAGE)
print(f'  the charge of a page of 100 messages (sum of the stored costs): {ms:.1f} ms, {rows[0]}')
ms, rows = median("SELECT position, value FROM messages WHERE source = {source:String} AND stage = {stage:String} AND position >= 50 AND position < 150 ORDER BY position", parameters=PAGE)
print(f'  the page itself, 100 messages, {sum(len(r["value"]) for r in rows) / 1024:.0f} KiB: {ms:.1f} ms')
ms, rows = median("SELECT position FROM messages WHERE source = {source:String} AND stage = {stage:String} AND message_id = {id:String}", parameters=PAGE + [('id', f'm{SESSION * MESSAGES + 77}')])
print(f'  where a message stands (by its id, within the session): {ms:.1f} ms, {rows}')

print(f'\n3. Find and the archive\'s literal search (a substring of the fold); load {lab.load()}')
needle = one(f"SELECT substring(fold, 400, 13) AS needle FROM messages WHERE source = 's{SESSION:06d}' AND position = 120")['needle']
for label, where in (('one session of 200 messages', f"source = 's{SESSION:06d}' AND stage = 'stage-a'"), ('one session of 10 000 messages', "source = 'large' AND stage = 'stage-a'")):
    ms, rows = median(f"SELECT count() AS n, min(position) AS first FROM messages WHERE {where} AND position(fold, {{needle:String}}) > 0", parameters=[('needle', needle)], settings=[('use_skip_indexes', '0')])
    print(f'  Find in {label}, scan: {ms:.0f} ms, {rows[0]}')
scopes = [('the 20 sessions of one owner', [f's{n:06d}' for n in range(7, SESSIONS, 100)]), ('200 sessions of 10 owners', [f's{n:06d}' for n in range(SESSIONS) if n % 100 < 10]), ('all sessions', None)]
for label, sources in scopes:
    where = "1" if sources is None else "(source, stage) IN (" + ', '.join(f"('{s}', 'stage-a')" for s in sources) + ")"
    for form, predicate in (('position', "position(fold, {needle:String}) > 0"), ('LIKE', "fold LIKE concat('%', {needle:String}, '%')")):
        for index in (0, 1):
            text = f"SELECT count() AS n, uniqExact(source) AS sessions FROM messages WHERE {where} AND {predicate}"
            ms, rows = median(text, parameters=[('needle', needle)], settings=[('use_skip_indexes', str(index)), ('max_query_size', '8000000')], runs=5)
            used = [line for line in plan(text + ' SETTINGS max_query_size = 8000000' + ('' if index else ', use_skip_indexes = 0'), [('needle', needle)]) if 'Name:' in line or 'Granules' in line]
            print(f'  literal in {label}, {form}, skip indexes {"on" if index else "off"}: {ms:.0f} ms, {rows[0]}; plan {used[-2:]}')

print(f'\n4. lexical search of the pieces (text index over the words); load {lab.load()}')
sample = one("SELECT splitByChar(' ', words) AS w FROM pieces WHERE owner = 'owner-007' AND ordinal = 5 LIMIT 1")['w']
tokens = "['" + "', '".join(sample[3:5]) + "']"
for label, where in (('one owner (1 % of the pieces)', "owner = 'owner-007'"), ('10 owners', "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(10)) + ")"), ('all owners', '1')):
    for index in (1, 0):
        text = (f"SELECT source, max(length(arrayIntersect(splitByChar(' ', words), {tokens}))) AS score, count() AS pieces FROM pieces WHERE {where} AND hasAllTokens(words, {tokens}) "
                "GROUP BY source ORDER BY score DESC, source LIMIT 20")
        ms, rows = median(text, settings=[('use_skip_indexes', str(index))], runs=5)
        total = one(f"SELECT count() AS n FROM pieces WHERE {where} AND hasAllTokens(words, {tokens})", settings=[('use_skip_indexes', str(index))])['n']
        print(f'  two words, {label}, text index {"on" if index else "off"}: {ms:.0f} ms; pieces that hold both {total}, sources returned {len(rows)}')

print(f'\n5. semantic search: an exact scan of the vectors in scope ({PIECES} vectors of 1024 dimensions, {PIECES * 4096 / 1048576:.0f} MiB as numbers); load {lab.load()}')
query = one("SELECT embedding FROM vectors_1024 WHERE owner = 'owner-007' AND ordinal = 5 LIMIT 1")['embedding']
qparam = [('q', '[' + ','.join(repr(float(x)) for x in query) + ']')]
for label, where in (('one owner (1 % of the vectors)', "owner = 'owner-007'"), ('10 owners (10 %)', "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(10)) + ")"),
                     ('10 owners spread over the order', "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(0, 100, 10)) + ")"), ('all owners', '1')):
    for threads, split in (('4', False), ('16', False), ('16', True)):
        text = (f"SELECT source, min(cosineDistance(embedding, {{q:Array(Float32)}})) AS distance FROM vectors_1024 WHERE {where} GROUP BY source ORDER BY distance, source LIMIT 20")
        concurrent = [('merge_tree_min_rows_for_concurrent_read', '1'), ('merge_tree_min_bytes_for_concurrent_read', '1')] if split else []
        ms, rows = median(text, parameters=qparam, settings=[('max_threads', threads)] + concurrent, runs=5)
        print(f'  nearest 20 sessions, {label}, {threads} threads{", concurrent-read thresholds at 1" if split else ""}: {ms:.0f} ms (the nearest: {rows[0]["source"]}, {float(rows[0]["distance"]):.4f})')

print(f'\n7. the scope of a search read from control in the same statement ({JOBS // OWNERS} published sources an owner, of which {SESSIONS // OWNERS} hold pieces here); load {lab.load()}')
def scope(owned, column):
    tables = [('p0', 'pub', '')] if owned is None else [(f'p{n}', 'pub', owner + '/') for n, owner in enumerate(owned)]
    union = ' UNION ALL '.join(f"SELECT substring(key, 11) AS source, {column}[1] AS stage FROM {name}" for name, _, _ in tables)
    return tables, union
def bucket_scope(owned, column):
    tables = [('p0', 'pubset', '')] if owned is None else [(f'p{n}', 'pubset', owner + '/') for n, owner in enumerate(owned)]
    union = ' UNION ALL '.join(f"SELECT arrayJoin({column}) AS named FROM {name}" for name, _, _ in tables)
    return tables, f"SELECT splitByChar('|', named)[1] AS source, splitByChar('|', named)[2] AS stage FROM ({union})"
for form, make in (('a row for each source', scope), ('16 rows of arrays for each owner', bucket_scope)):
    for label, owned in (('one owner', ['owner-007']), ('10 owners', [f'owner-{n:03d}' for n in range(10)]), ('all owners', None)):
        restrict = '1' if owned is None else "owner IN ('" + "', '".join(owned) + "')"
        tables, union = make(owned, 'a2')
        ms, rows = select(f"SELECT count() AS sources FROM ({union})", tables, runs=5)
        print(f'  {form}; the scope alone, {label}: {ms:.0f} ms for {rows[0]["sources"]} sources')
        ms, rows = select(f"SELECT source, min(cosineDistance(embedding, {{q:Array(Float32)}})) AS distance FROM vectors_1024 WHERE {restrict} AND (source, stage) IN ({union}) GROUP BY source ORDER BY distance, source LIMIT 20",
                          tables, extra=qparam, settings=[('max_threads', '4')], runs=5)
        print(f'  {form}; nearest 20 sessions through that scope, {label}, 4 threads: {ms:.0f} ms (the nearest: {rows[0]["source"]}, {float(rows[0]["distance"]):.4f})')
        tables, union = make(owned, 'a1')
        ms, rows = select(f"SELECT source, count() AS pieces FROM pieces WHERE {restrict} AND (source, stage) IN ({union}) AND hasAllTokens(words, {tokens}) GROUP BY source ORDER BY pieces DESC, source LIMIT 20",
                          tables, settings=[('max_threads', '4')], runs=5)
        print(f'  {form}; two words through that scope, {label}: {ms:.0f} ms, sources returned {len(rows)}')

print(f'\n6. a window of a raw file; load {lab.load()}')
for label, low, high in (('1 MiB', 20 * 1048576, 21 * 1048576), ('4 MiB', 20 * 1048576 + 5000, 24 * 1048576 + 5000)):
    text = ("SELECT byte_offset, content FROM raw WHERE source = 'large' AND stage = 'stage-a' AND file = 0 AND byte_offset > {low:UInt64} - 1048576 AND byte_offset < {high:UInt64} ORDER BY byte_offset")
    ms, rows = median(text, parameters=[('low', str(low)), ('high', str(high))], runs=5)
    got = sum(len(r['content']) for r in rows)
    print(f'  a window of {label} at offset {low}: {ms:.0f} ms, {len(rows)} segments, {got} bytes fetched to cut {high - low} from')
ms, rows = median("SELECT count() AS segments, sum(length(content)) AS bytes FROM raw WHERE source = 'large' AND stage = 'stage-a' AND file = 0", runs=5)
print(f'  the size of the file from its segments: {ms:.0f} ms, {rows[0]}')
print(f'\nload at the end {lab.load()}')
lab.drop_database(admin, db)
