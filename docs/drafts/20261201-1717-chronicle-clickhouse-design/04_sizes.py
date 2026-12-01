#!/usr/bin/env python3
"""Experiment 04: what Chronicle's reads cost at sizes that can be generated here (the design's section 5).

Tables as section 2 lays them out, filled by the server itself (INSERT ... SELECT FROM numbers): 100 owners; a queue
index, a job kind and a search scope kind in `control`; messages with their fold (ORDER BY source, stage, position);
pieces with their words under a text index, and vectors of 1024 dimensions without an index (both ORDER BY owner,
source, stage, ordinal); raw segments of 1 MiB. The text is words of letters and digits (35 symbols) with frequent
short words; it is generated, not real.

How each figure is taken (corrected after review: the first version repeated one statement and kept the median, and
from the second run on the server's query condition cache skipped every granule without a match, so its "scans" of
the folds were not scans):
  - every statement is sent with use_query_condition_cache = 0 (lab.EXTRA) and with the engine's use_query_cache = 0;
  - a search is run once for each of five needles, word pairs or query vectors of its own, never the same one twice;
  - every run's time is printed, the median after them;
  - max_threads = 4 for each statement (the host has 128 cores), but where a line names another number.

Usage: 04_sizes.py [scale, default 1.0: 2 000 sessions of 200 messages, 200 000 pieces and vectors]
"""
import json, random, statistics, sys, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
lab.EXTRA.append(('use_query_condition_cache', '0'))
SCALE = float(sys.argv[1]) if len(sys.argv) > 1 else 1.0
OWNERS = 100
SESSIONS = int(2000 * SCALE); MESSAGES = 200
PIECES = int(200000 * SCALE)           # pieces and their vectors: 100 a session
JOBS, OPEN = 50000, 2000
random.seed(4)
admin = lab.Conn(timeout=1800)
db = lab.fresh_database(admin, 'ponygirls_cd_s_')
print(f'server {admin.ok("default", "SELECT version()").text().strip()} database {db} scale {SCALE} load {lab.load()}')
def one(text, **kw): return admin.ok(db, text + ' FORMAT JSONEachRow', **kw).one()
def size(table):
    parts = admin.ok('default', f"SELECT count() AS parts, sum(rows) AS rows, sum(bytes_on_disk) AS bytes, sum(data_uncompressed_bytes) AS raw FROM system.parts WHERE database = '{db}' AND table = '{table}' AND active FORMAT JSONEachRow").one()
    return f'{parts["rows"]} rows, {parts["parts"]} parts, {int(parts["bytes"]) / 1048576:.0f} MiB on disk, {int(parts["raw"]) / 1048576:.0f} MiB uncompressed'
def once(text, settings=(), parameters=()):
    sent = list(settings) if any(name == 'max_threads' for name, _ in settings) else [('max_threads', '4')] + list(settings)
    start = time.perf_counter()
    answer = admin.run(db, text + ' FORMAT JSONEachRow', settings=sent, parameters=list(parameters), seconds=300)
    elapsed = (time.perf_counter() - start) * 1000
    assert answer.acknowledged(), (answer.told(), answer.text()[:400])
    return elapsed, answer.rows()
def shown(times): return f'{statistics.median(times):.0f} ms (runs {", ".join(f"{t:.0f}" for t in times)})'
def repeated(text, settings=(), parameters=(), runs=5):
    """The same statement `runs` times (a statement without a predicate that the condition cache could serve)."""
    results = [once(text, settings, parameters) for _ in range(runs)]
    return shown([ms for ms, _ in results]), results[-1][1]
def varied(statements):
    """One run for each (text, settings, parameters): no statement twice."""
    results = [once(*statement) for statement in statements]
    return shown([ms for ms, _ in results]), [rows for _, rows in results]
def plan(text, parameters=()):
    text_ = admin.ok(db, 'EXPLAIN indexes = 1 ' + text, parameters=list(parameters)).text()
    return [line.strip() for line in text_.splitlines() if any(word in line for word in ('Name:', 'Granules:'))]

lab.create_engine_tables(admin, db)
WORD = "lower(base58Encode(reinterpretAsString(toUInt32(1 + intDiv(cityHash64(number, i) % 1000000, 1 + cityHash64(i, number) % 997)))))"
WORDS = "arrayStringConcat(arrayMap(i -> " + WORD + ", range({n})), ' ')"
admin.ok(db, f"""CREATE TABLE messages(source String, stage String, position UInt32, message_id String, value String, fold String, cost UInt32)
    ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}""")
admin.ok(db, f"""CREATE TABLE messages_grams(source String, stage String, position UInt32, fold String,
    INDEX fold_grams fold TYPE text(tokenizer = ngrams(3))) ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}""")
for name, index in (('fragments', ''), ('fragments_grams', ', INDEX value_grams value TYPE text(tokenizer = ngrams(3))')):
    admin.ok(db, f"CREATE TABLE {name}(owner String, source String, stage String, ordinal UInt32, value String{index}) ENGINE = MergeTree ORDER BY (owner, source, stage, ordinal) {lab.STAGED_SETTINGS}")
admin.ok(db, f"""CREATE TABLE pieces(owner String, source String, stage String, ordinal UInt32, value String, words String,
    INDEX words_text words TYPE text(tokenizer = splitByNonAlpha)) ENGINE = MergeTree ORDER BY (owner, source, stage, ordinal) {lab.STAGED_SETTINGS}""")
admin.ok(db, f"""CREATE TABLE vectors_1024(owner String, source String, stage String, ordinal UInt32, embedding Array(Float32),
    CONSTRAINT dimension CHECK length(embedding) = 1024) ENGINE = MergeTree ORDER BY (owner, source, stage, ordinal) {lab.STAGED_SETTINGS}""")
admin.ok(db, f"CREATE TABLE raw(source String, stage String, file UInt32, byte_offset UInt64, content String) ENGINE = MergeTree ORDER BY (source, stage, file, byte_offset) {lab.STAGED_SETTINGS}")

def timed(label, action):
    start = time.perf_counter(); action(); print(f'  {label}: {time.perf_counter() - start:.0f} s')
SOURCE = "concat('s', leftPad(toString({expr}), 6, '0'))"
OWNER = "concat('owner-', leftPad(toString(({expr}) % 100), 3, '0'))"
print('fill:')
timed('messages filled', lambda: admin.ok(db, f"""INSERT INTO messages SELECT {SOURCE.format(expr=f'intDiv(number, {MESSAGES})')}, 'stage-a', number % {MESSAGES}, concat('m', toString(number)),
    concat('{{"text":"', {WORDS.format(n=300)}, '"}}') AS value, {WORDS.format(n=300)} AS fold, length(value) + 12 FROM numbers({SESSIONS * MESSAGES})""", seconds=1800))
timed('one session of 10 000 messages filled', lambda: admin.ok(db, f"""INSERT INTO messages SELECT 'large', 'stage-a', number, concat('L', toString(number)),
    concat('{{"text":"', {WORDS.format(n=300)}, '"}}') AS value, {WORDS.format(n=300)} AS fold, length(value) + 12 FROM numbers(10000000, 10000)""", seconds=1800))
timed('pieces filled', lambda: admin.ok(db, f"""INSERT INTO pieces SELECT {OWNER.format(expr='intDiv(number, 100)')}, {SOURCE.format(expr='intDiv(number, 100)')}, 'stage-p', number % 100,
    concat('{{"text":"', {WORDS.format(n=80)}, '"}}'), {WORDS.format(n=80)} FROM numbers({PIECES})""", seconds=1800))
timed('vectors filled', lambda: admin.ok(db, f"""INSERT INTO vectors_1024 SELECT {OWNER.format(expr='intDiv(number, 100)')}, {SOURCE.format(expr='intDiv(number, 100)')}, 'stage-v', number % 100,
    arrayMap(i -> toFloat32(toInt32(cityHash64(number, i) % 2001) - 1000) / 1000, range(1024)) FROM numbers({PIECES})""", settings=[('max_insert_threads', '8')], seconds=1800))
timed('raw filled: one file of 64 MiB in segments of 1 MiB', lambda: admin.ok(db, """INSERT INTO raw SELECT 'large', 'stage-a', 0, number * 1048576, concat(repeat(concat(hex(cityHash64(number)), '{"line":"', hex(sipHash128(number)), '"}\\n'), 17476), repeat('x', 1048576 - 17476 * 60 - 1), '\\n') FROM numbers(64)""", seconds=1800))
for table in ('messages', 'pieces', 'vectors_1024', 'raw'):
    timed(f'{table} merged into one part', lambda: admin.ok(db, f'OPTIMIZE TABLE {table} FINAL', seconds=1800))
    print(f'  {table}: {size(table)}')
# the same folds under a text index of trigrams, to learn what the index costs to build and what it saves
timed('messages_grams filled (the folds again, with INDEX fold TYPE text(tokenizer = ngrams(3)))', lambda: admin.ok(db, "INSERT INTO messages_grams SELECT source, stage, position, fold FROM messages", seconds=1800))
timed('messages_grams merged into one part', lambda: admin.ok(db, 'OPTIMIZE TABLE messages_grams FINAL', seconds=1800))
fold_bytes = int(one("SELECT sum(length(fold)) AS b FROM messages")['b'])
def index_bytes(table):
    found = admin.ok('default', f"SELECT sum(secondary_indices_compressed_bytes) AS idx FROM system.parts WHERE database = '{db}' AND table = '{table}' AND active FORMAT JSONEachRow").one()
    return int(found['idx']) / 1048576
print(f'  messages_grams: {size("messages_grams")}; of that the index {index_bytes("messages_grams"):.0f} MiB; the folds are {fold_bytes / 1048576:.0f} MiB as text')
# the archive's fragments stand-in: the same folds, one a row, ordered by owner as 2.3 orders `ch_fragments`; without and with the index
FRAGMENTS = "SELECT if(source = 'large', 'owner-999', concat('owner-', leftPad(toString(toUInt32(substring(source, 2)) % 100), 3, '0'))), source, stage, position, fold FROM messages"
for name in ('fragments', 'fragments_grams'):
    timed(f'{name} filled', lambda: admin.ok(db, f"INSERT INTO {name} {FRAGMENTS}", seconds=1800))
    timed(f'{name} merged into one part', lambda: admin.ok(db, f'OPTIMIZE TABLE {name} FINAL', seconds=1800))
    print(f'  {name}: {size(name)}' + (f'; of that the index {index_bytes(name):.0f} MiB' if name.endswith('grams') else ''))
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
flush([dict(kind='jobq', key=job, body='', s1=owner, s2='p1', t1=(stamp - index_) * 1000, a1=['fresh']) for index_, (job, owner, source) in enumerate(jobs)])
flush([dict(kind='jobq', key=job, deleted=1) for job, owner, source in jobs[OPEN:]])
flush([dict(kind='src', key=source, body='{"head":2,"published":"g"}', s1=owner, s2='stage-a', a1=['stage-p'], a2=['stage-v']) for job, owner, source in jobs])
# what a search's scope is read from: for each published source the stage and the range of ordinals its generation holds, keyed by owner
flush([dict(kind='pub', key=f'{owner}/{source}', body='g', a1=['stage-p'], a2=['stage-v'], n1=0, n2=99) for job, owner, source in jobs])
# the same as 16 rows of arrays for each owner (a row for the sources of one bucket)
buckets = {}
for job, owner, source in jobs: buckets.setdefault(f'{owner}/{int(source[1:]) // 100 % 16:02d}', []).append(source)
flush([dict(kind='pubset', key=key, body='', a1=[f'{name}|stage-p' for name in names], a2=[f'{name}|stage-v' for name in names]) for key, names in buckets.items()])
admin.ok(db, 'OPTIMIZE TABLE control FINAL', seconds=900)
print(f'  control: {size("control")}; head {slot}')
HEAD = [('snapshot_head', str(slot)), ('snapshot_deadline', str(stamp + 7200000))]

def select(text, tables, extra=(), settings=(), runs=5):
    statement, parameters = lab.snapshot_select(text, tables)
    return repeated(statement[:-len(' FORMAT JSONEachRow')], settings=[('readonly', '2')] + list(settings), parameters=parameters + HEAD + list(extra), runs=runs)

print(f'\n1. the claim\'s candidates statement and the page of statuses; load {lab.load()}')
CANDIDATES = "SELECT key, s1 AS owner, t1 FROM q WHERE s2 IN ('p1') AND s1 IN (SELECT key FROM u) ORDER BY t1 ASC, key ASC LIMIT 8"
took, rows = select(CANDIDATES, [('q', 'jobq', ''), ('u', 'user', '')])
print(f'  candidates over the queue index, {JOBS} keys of which {OPEN} live (tombstones not collected): {took}')
five = owners[:5]
took, rows = select("SELECT count() AS total, arraySlice(arraySort(groupArray(key)), 1, 100) AS page FROM j WHERE s1 IN ('" + "', '".join(five) + "')", [('j', 'job', '')])
print(f'  statuses for a reader who may read 5 of 100 owners, jobs keyed by id ({JOBS} keys read): {took}, total {rows[0]["total"]}')
text = ' UNION ALL '.join(f'SELECT key FROM j{n}' for n in range(5))
took, rows = select(f"SELECT count() AS total, arraySlice(arraySort(groupArray(key)), 1, 100) AS page FROM ({text})", [(f'j{n}', 'jobby', owner + '/') for n, owner in enumerate(five)])
print(f'  the same over an index kind keyed by owner (5 prefixes, {rows[0]["total"]} keys read): {took}')
start = time.perf_counter()
for rule in lab.collection_rules(slot): admin.ok(db, 'ALTER TABLE control DELETE WHERE ' + rule, settings=[('mutations_sync', '2')], seconds=600)
print(f'  collection at the head (the two deletes of 3.2): {(time.perf_counter() - start) * 1000:.0f} ms; control: {size("control")}')
took, rows = select(CANDIDATES, [('q', 'jobq', ''), ('u', 'user', '')])
print(f'  candidates after collection ({OPEN} keys): {took}')

print(f'\n2. a session read; load {lab.load()}')
SESSION = SESSIONS // 3
def page(session): return [('source', f's{session:06d}'), ('stage', 'stage-a')]
took, results = varied([("SELECT sum(cost) AS bytes, count() AS n FROM messages WHERE source = {source:String} AND stage = {stage:String} AND position >= 50 AND position < 150", (), page(SESSION + n)) for n in range(5)])
print(f'  the charge of a page of 100 messages (sum of the stored costs), five sessions: {took}, {results[0][0]}')
took, results = varied([("SELECT position, value FROM messages WHERE source = {source:String} AND stage = {stage:String} AND position >= 50 AND position < 150 ORDER BY position", (), page(SESSION + 10 + n)) for n in range(5)])
print(f'  the page itself, 100 messages, {sum(len(r["value"]) for r in results[0]) / 1024:.0f} KiB, five sessions: {took}')
took, results = varied([("SELECT position FROM messages WHERE source = {source:String} AND stage = {stage:String} AND message_id = {id:String}", (), page(SESSION + 20 + n) + [('id', f'm{(SESSION + 20 + n) * MESSAGES + 77}')]) for n in range(5)])
print(f'  where a message stands (by its id, within a session of 200), five sessions: {took}, {results[0]}')
took, results = varied([("SELECT position FROM messages WHERE source = 'large' AND stage = 'stage-a' AND message_id = {id:String}", (), [('id', f'L{10000000 + 1234 * (n + 1)}')]) for n in range(5)])
print(f'  where a message stands in the session of 10 000 messages: {took}, {results[0]}')

print(f'\n3. Find and the archive\'s literal search: a substring of the fold; load {lab.load()}')
def needles(count, table, column, where, offset, length=13):
    """Substrings that are in the text: one of a row of its own for each run."""
    found = admin.ok(db, f"SELECT substring({column}, {offset}, {length}) AS needle FROM {table} WHERE {where} AND length({column}) > {offset + length} ORDER BY cityHash64(source, {offset}, {length}, {column}) LIMIT {count} FORMAT JSONEachRow").rows()
    return [row['needle'] for row in found]
ABSENT = ['qzj xvk qzw jx', 'zzq jvx kqq zj', 'xjq zkv wqz jq', 'vqx zjk qxz wj', 'jzx qkv zqw xj']
def compare(label, scan_table, grams_table, column, where, groups, counted):
    """Each group of needles once by a scan (position) and once through the trigram index (LIKE), the answers compared."""
    for kind, values in groups:
        took, results = varied([(f"SELECT count() AS n, {counted} AS first FROM {scan_table} WHERE {where} AND position({column}, {{needle:String}}) > 0", (), [('needle', value)]) for value in values])
        scan_counts = [int(r[0]['n']) for r in results]
        print(f'  {label}, scan (position), {kind}: {took}; matches {scan_counts}')
        text = f"SELECT count() AS n, {counted} AS first FROM {grams_table} WHERE {where} AND {column} LIKE concat('%', {{needle:String}}, '%')"
        took, results = varied([(text, (), [('needle', value)]) for value in values])
        used = [line for line in plan(text, [('needle', values[0])]) if 'Name:' in line or 'Granules' in line]
        print(f'  {label}, the trigram index (LIKE), {kind}: {took}; the same matches as the scan: {[int(r[0]["n"]) for r in results] == scan_counts}; plan {used[-2:]}')
print(' Find: the messages of one session, a table ordered by (source, stage, position)')
for label, where in (('one session of 200 messages', f"source = 's{SESSION:06d}' AND stage = 'stage-a'"), ('one session of 10 000 messages', "source = 'large' AND stage = 'stage-a'")):
    scope_bytes = int(one(f"SELECT sum(length(fold)) AS b FROM messages WHERE {where}")['b'])
    compare(f'Find in {label} ({scope_bytes / 1048576:.1f} MiB of fold)', 'messages', 'messages_grams', 'fold', where,
            [('five needles that are there', needles(5, 'messages', 'fold', where, 300)), ('five needles that are not there', ABSENT)], 'min(position)')
print(' the archive\'s literal search: fragments ordered by (owner, source, stage, ordinal)')
ten = "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(10)) + ")"
for label, where in (('one owner', "owner = 'owner-007'"), ('10 owners side by side', ten), ('all owners', '1')):
    scope_bytes = int(one(f"SELECT sum(length(value)) AS b FROM fragments WHERE {where}")['b'])
    compare(f'literal under {label} ({scope_bytes / 1048576:.0f} MiB of fragments)', 'fragments', 'fragments_grams', 'value', where,
            [('five needles of 13 characters that are there', needles(5, 'fragments', 'value', where, 500 + len(label))), ('five that are not there', ABSENT)], 'uniqExact(source)')
print(' the length of the needle, under all owners')
for length in (3, 5, 8):
    compare(f'literal under all owners, needles of {length} characters', 'fragments', 'fragments_grams', 'value', '1',
            [('five that are there', needles(5, 'fragments', 'value', "owner = 'owner-042'", 700, length))], 'uniqExact(source)')

print(f'\n4. lexical search of the pieces (text index over the words); load {lab.load()}')
samples = admin.ok(db, "SELECT splitByChar(' ', words) AS w FROM pieces WHERE owner = 'owner-007' AND ordinal IN (5, 15, 25, 35, 45) AND source = 's000007' ORDER BY ordinal FORMAT JSONEachRow").rows()
pairs = ["['" + "', '".join(sorted(sample['w'], key=len)[-2:]) + "']" for sample in samples]
for label, where in (('one owner (1 % of the pieces)', "owner = 'owner-007'"), ('10 owners', "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(10)) + ")"), ('all owners', '1')):
    for index_ in (1, 0):
        statements = [((f"SELECT source, max(length(arrayIntersect(splitByChar(' ', words), {tokens}))) AS score, count() AS pieces FROM pieces WHERE {where} AND hasAllTokens(words, {tokens}) "
                        "GROUP BY source ORDER BY score DESC, source LIMIT 20"), [('use_skip_indexes', str(index_))], ()) for tokens in pairs]
        took, results = varied(statements)
        print(f'  two words, five pairs, {label}, text index {"on" if index_ else "off"}: {took}; sources returned {[len(r) for r in results]}')

print(f'\n5. semantic search: an exact scan of the vectors in scope ({PIECES} vectors of 1024 dimensions, {PIECES * 4096 / 1048576:.0f} MiB as numbers); load {lab.load()}')
queries = [row['embedding'] for row in admin.ok(db, "SELECT embedding FROM vectors_1024 WHERE owner = 'owner-007' AND source = 's000007' AND ordinal IN (5, 15, 25, 35, 45) ORDER BY ordinal FORMAT JSONEachRow").rows()]
qparams = [[('q', '[' + ','.join(repr(float(x)) for x in query) + ']')] for query in queries]
for label, where in (('one owner (1 % of the vectors)', "owner = 'owner-007'"), ('10 owners (10 %)', "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(10)) + ")"),
                     ('10 owners spread over the order', "owner IN (" + ', '.join(f"'owner-{n:03d}'" for n in range(0, 100, 10)) + ")"), ('all owners', '1')):
    for threads, split in (('4', False), ('16', False), ('16', True)):
        text = (f"SELECT source, min(cosineDistance(embedding, {{q:Array(Float32)}})) AS distance FROM vectors_1024 WHERE {where} GROUP BY source ORDER BY distance, source LIMIT 20")
        concurrent = [('merge_tree_min_rows_for_concurrent_read', '1'), ('merge_tree_min_bytes_for_concurrent_read', '1')] if split else []
        took, results = varied([(text, [('max_threads', threads)] + concurrent, qparam) for qparam in qparams])
        print(f'  nearest 20 sessions, five query vectors, {label}, {threads} threads{", concurrent-read thresholds at 1" if split else ""}: {took}')

print(f'\n7. the scope of a search read from control in the same statement ({JOBS // OWNERS} published sources an owner, of which {SESSIONS // OWNERS} hold pieces here); load {lab.load()}')
def scope(owned, column):
    tables = [('p0', 'pub', '')] if owned is None else [(f'p{n}', 'pub', owner + '/') for n, owner in enumerate(owned)]
    union = ' UNION ALL '.join(f"SELECT substring(key, 11) AS source, {column}[1] AS stage, n1 AS lo, n2 AS hi FROM {name}" for name, _, _ in tables)
    return tables, union
def bucket_scope(owned, column):
    tables = [('p0', 'pubset', '')] if owned is None else [(f'p{n}', 'pubset', owner + '/') for n, owner in enumerate(owned)]
    union = ' UNION ALL '.join(f"SELECT arrayJoin({column}) AS named FROM {name}" for name, _, _ in tables)
    return tables, f"SELECT splitByChar('|', named)[1] AS source, splitByChar('|', named)[2] AS stage FROM ({union})"
tokens = pairs[0]
for label, owned in (('one owner', ['owner-007']), ('10 owners', [f'owner-{n:03d}' for n in range(10)]), ('all owners', None)):
    restrict = '1' if owned is None else "owner IN ('" + "', '".join(owned) + "')"
    restrict_v = '1' if owned is None else "v.owner IN ('" + "', '".join(owned) + "')"
    tables, union = scope(owned, 'a2')
    took, rows = select(f"SELECT count() AS sources FROM ({union})", tables)
    print(f'  a row for each source; the scope alone, {label}: {took} for {rows[0]["sources"]} sources')
    took, rows = select(f"SELECT source, min(cosineDistance(embedding, {{q:Array(Float32)}})) AS distance FROM vectors_1024 WHERE {restrict} AND (source, stage) IN (SELECT source, stage FROM ({union})) GROUP BY source ORDER BY distance, source LIMIT 20",
                        tables, extra=qparams[0], settings=[('max_threads', '4')])
    print(f'  a row for each source; nearest 20 sessions through that scope (membership of the stage), {label}, 4 threads: {took}')
    took, rows = select(f"SELECT source, min(cosineDistance(embedding, {{q:Array(Float32)}})) AS distance FROM vectors_1024 AS v INNER JOIN ({union}) AS s ON v.source = s.source AND v.stage = s.stage "
                        f"WHERE {restrict_v} AND v.ordinal >= s.lo AND v.ordinal <= s.hi GROUP BY source ORDER BY distance, source LIMIT 20",
                        tables, extra=qparams[0], settings=[('max_threads', '4')])
    print(f'  a row for each source; nearest 20 sessions through that scope with each stage\'s range of ordinals (a join), {label}, 4 threads: {took}')
    tables, union = scope(owned, 'a1')
    took, rows = select(f"SELECT source, count() AS pieces FROM pieces WHERE {restrict} AND (source, stage) IN (SELECT source, stage FROM ({union})) AND hasAllTokens(words, {tokens}) GROUP BY source ORDER BY pieces DESC, source LIMIT 20",
                        tables, settings=[('max_threads', '4')])
    print(f'  a row for each source; two words through that scope (membership), {label}: {took}, sources returned {len(rows)}')
    took, rows = select(f"SELECT source, count() AS pieces FROM pieces AS v INNER JOIN ({union}) AS s ON v.source = s.source AND v.stage = s.stage WHERE {restrict_v} AND v.ordinal >= s.lo AND v.ordinal <= s.hi "
                        f"AND hasAllTokens(words, {tokens}) GROUP BY source ORDER BY pieces DESC, source LIMIT 20", tables, settings=[('max_threads', '4')])
    print(f'  a row for each source; two words through that scope with ranges (a join), {label}: {took}, sources returned {len(rows)}')
    tables, union = bucket_scope(owned, 'a2')
    took, rows = select(f"SELECT count() AS sources FROM ({union})", tables)
    print(f'  16 rows of arrays for each owner; the scope alone, {label}: {took} for {rows[0]["sources"]} sources')

print(f'\n6. a window of a raw file of segments of 1 MiB (larger rows: experiment 05); load {lab.load()}')
for label, low, length in (('1 MiB', 20 * 1048576, 1048576), ('4 MiB', 20 * 1048576 + 5000, 4 * 1048576)):
    text = ("SELECT byte_offset, base64Encode(substring(content, toUInt64(greatest({low:Int64} - toInt64(byte_offset), 0)) + 1, toUInt64(least({low:Int64} + {length:Int64}, toInt64(byte_offset) + toInt64(length(content))) - greatest({low:Int64}, toInt64(byte_offset))))) AS bytes "
            "FROM raw WHERE source = 'large' AND stage = 'stage-a' AND file = 0 AND byte_offset < {low:UInt64} + {length:UInt64} AND byte_offset + length(content) > {low:UInt64} ORDER BY byte_offset")
    took, results = varied([(text, (), [('low', str(low + n * 3 * 1048576)), ('length', str(length))]) for n in range(5)])
    import base64
    got = [sum(len(base64.b64decode(r['bytes'])) for r in result) for result in results]
    print(f'  a window of {label}, cut in the statement and sent as base64, five offsets: {took}; {len(results[0])} segments touched, bytes of content in each answer {got} (asked {length})')
    assert all(value == length for value in got)
took, rows = repeated("SELECT count() AS segments, sum(length(content)) AS bytes FROM raw WHERE source = 'large' AND stage = 'stage-a' AND file = 0")
print(f'  the size of the file from its segments: {took}, {rows[0]}')
print(f'\nload at the end {lab.load()}')
lab.drop_database(admin, db)
