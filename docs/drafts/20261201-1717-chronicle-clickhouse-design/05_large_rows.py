#!/usr/bin/env python3
"""Experiment 05: staged rows as large as a record may be (the design's 2.3 and 2.4, raw and messages).

A raw segment is whole lines of at most 1 MiB "unless one line is longer" (EpochWriter.scala:31), and a line is a record
of up to maxRecordBytes: 32 MiB by default, 128 MiB at the most (Core.scala:159-163). A message's text derives from its
record. So one staged row can be that large. Measured here, with the engine's settings for a staged INSERT (one
thread, both fsyncs, a token):
  A  the staged INSERT of one raw row of 1, 32 and 128 MiB (a line of JSON with quotes, backslashes and characters of
     two and three bytes);
  B  a window of 4 MiB of such a row, cut in the statement (substring over the bytes) and sent as base64, at five
     offsets of its own, compared byte for byte with the content; and the same row fetched whole, as the first version
     of the design had it;
  C  why base64: the same cut sent as a JSON string, where the window's ends fall inside a character;
  D  a message page at the port's bound: 100 messages of 640 KiB (64 MiB of stored values), fetched as JSON strings
     and as base64, and the size of each answer.
  E  message ids in a session of 2 000 000 messages (the harness's deployment limit): whether any id of a part of
     5 000 messages is in the session already (the check that a unique key makes today), and where a message stands
     by its id.
Every statement is sent with use_query_condition_cache = 0; no statement is sent twice.
"""
import base64, json, statistics, sys, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
lab.EXTRA.append(('use_query_condition_cache', '0'))
MiB = 1048576
admin = lab.Conn(timeout=1800)
db = lab.fresh_database(admin, 'ponygirls_cd_l_')
print(f'server {admin.ok("default", "SELECT version()").text().strip()} database {db} load {lab.load()}')
admin.ok(db, f"CREATE TABLE raw(source String, stage String, file UInt32, byte_offset UInt64, content String) ENGINE = MergeTree ORDER BY (source, stage, file, byte_offset) {lab.STAGED_SETTINGS}")
admin.ok(db, f"CREATE TABLE messages(source String, stage String, position UInt32, value String, cost UInt64) ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}")


def line(size):
    """One line (a record) of about `size` bytes of UTF-8: JSON with quotes, a backslash, é (2 bytes) and € (3 bytes)."""
    pieces, total, n = [], 0, 0
    while total < size - 1:
        piece = '{"n":%d,"t":"é€ \\"q\\" x\\\\y"}' % n
        pieces.append(piece); total += len(piece) + 3; n += 1      # é and € are 2 and 3 bytes: 3 more than their 2 characters
    return ''.join(pieces) + '\n'


def body(rows): return ''.join(json.dumps(row, ensure_ascii=False, separators=(',', ':')) + '\n' for row in rows).encode('utf-8')
def timed(action):
    start = time.perf_counter(); result = action(); return result, (time.perf_counter() - start) * 1000


print(f'\nA. the staged INSERT of one raw row; load {lab.load()}')
contents = {}
for label, size in (('1 MiB', MiB), ('32 MiB', 32 * MiB), ('128 MiB', 128 * MiB)):
    times = []
    for attempt in range(3):
        text = line(size); encoded = text.encode('utf-8')
        payload = body([{'source': f'big-{label}-{attempt}', 'stage': 'stage-a', 'file': 0, 'byte_offset': 0, 'content': text}])
        answer, ms = timed(lambda: admin.run(db, 'INSERT INTO raw FORMAT JSONEachRow', settings=lab.stage_settings(uuid.uuid4().hex + '/1'), rows=payload, seconds=600))
        assert answer.acknowledged(), (answer.told(), answer.text()[:300])
        times.append(ms)
        if attempt == 0: contents[label] = encoded
    print(f'  one row of {len(contents[label]) / MiB:.1f} MiB of content, the request\'s body {len(payload) / MiB:.1f} MiB: {statistics.median(times):.0f} ms (runs {", ".join(f"{t:.0f}" for t in times)})')

WINDOW = ("SELECT base64Encode(substring(content, {from:UInt64} + 1, {length:UInt64})) AS bytes FROM raw "
          "WHERE source = {source:String} AND stage = 'stage-a' AND file = 0 AND byte_offset = 0 FORMAT JSONEachRow")
print(f'\nB. a window of 4 MiB of one row; load {lab.load()}')
for label in ('1 MiB', '32 MiB', '128 MiB'):
    content = contents[label]; times, exact, sizes = [], [], []
    length = min(4 * MiB, len(content))
    for n in range(5):
        start = (len(content) - length) * n // 4 + (3 if n in (1, 2, 3) and len(content) > length else 0)   # ends inside a character at the middle offsets
        start = min(start, len(content) - length)
        answer, ms = timed(lambda: admin.run(db, WINDOW, settings=[('max_threads', '4')], parameters=[('from', str(start)), ('length', str(length)), ('source', f'big-{label}-0')], seconds=600))
        assert answer.acknowledged(), (answer.told(), answer.text()[:300])
        got = base64.b64decode(answer.one()['bytes'])
        times.append(ms); exact.append(got == content[start:start + length]); sizes.append(len(answer.body))
    print(f'  a window of {length / MiB:.0f} MiB of the row of {label}, five offsets: {statistics.median(times):.0f} ms (runs {", ".join(f"{t:.0f}" for t in times)}); '
          f'equal to the content\'s bytes {exact}; the answer {max(sizes) / MiB:.1f} MiB')
    answer, ms = timed(lambda: admin.run(db, "SELECT content FROM raw WHERE source = {source:String} AND stage = 'stage-a' AND file = 0 AND byte_offset = 0 FORMAT JSONEachRow",
                                         settings=[('max_threads', '4')], parameters=[('source', f'big-{label}-1')], seconds=600))
    print(f'  the same row fetched whole as a JSON string: {ms:.0f} ms, the answer {len(answer.body) / MiB:.1f} MiB (the engine\'s bound for an answer is 64 MiB)')

print(f'\nC. the cut sent as a JSON string instead of base64; load {lab.load()}')
content = contents['32 MiB']
position = content.index('é'.encode('utf-8')) + 1          # the second byte of a character of two
answer = admin.run(db, "SELECT substring(content, {from:UInt64} + 1, 64) AS piece FROM raw WHERE source = 'big-32 MiB-2' AND stage = 'stage-a' FORMAT JSONEachRow", parameters=[('from', str(position))])
try:
    answer.body.decode('utf-8'); decoded = 'decodes as UTF-8'
except UnicodeDecodeError as error:
    decoded = f'is not UTF-8 ({error.reason} at byte {error.start})'
print(f'  64 bytes from the middle of a character, as a JSON string: answered {answer.told()}; the answer\'s body {decoded}')

print(f'\nD. a message page at the port\'s bound of 64 MiB; load {lab.load()}')
value = json.dumps({'id': 'm', 'role': 'assistant', 'text': line(640 * 1024 - 64)}, ensure_ascii=False, separators=(',', ':'))
rows = [{'source': 'page', 'stage': 'stage-a', 'position': position_, 'value': value, 'cost': len(value.encode('utf-8')) + 12} for position_ in range(100)]
for start in range(0, 100, 20):
    payload = body(rows[start:start + 20])
    answer, ms = timed(lambda: admin.run(db, 'INSERT INTO messages FORMAT JSONEachRow', settings=lab.stage_settings(uuid.uuid4().hex + '/1'), rows=payload, seconds=600))
    assert answer.acknowledged(), (answer.told(), answer.text()[:300])
    if start == 0: print(f'  a staged INSERT of 20 such messages, the body {len(payload) / MiB:.1f} MiB: {ms:.0f} ms')
stored = len(value.encode('utf-8'))
print(f'  100 messages of {stored / 1024:.0f} KiB each: {100 * stored / MiB:.1f} MiB of stored values')
for label, column in (('as JSON strings', 'value'), ('as base64', 'base64Encode(value) AS value')):
    for low, high in ((0, 100), (0, 50)):
        answer, ms = timed(lambda: admin.run(db, f"SELECT position, {column} FROM messages WHERE source = 'page' AND stage = 'stage-a' AND position >= {low} AND position < {high} ORDER BY position FORMAT JSONEachRow",
                                             settings=[('max_threads', '4'), ('max_result_bytes', '0')], seconds=600))
        assert answer.acknowledged(), (answer.told(), answer.text()[:300])
        print(f'  the page of {high - low} messages {label}: {ms:.0f} ms, the answer {len(answer.body) / MiB:.1f} MiB')
print(f'\nE. message ids in a session of 2 000 000 messages; load {lab.load()}')
admin.ok(db, f"CREATE TABLE ids(source String, stage String, position UInt32, message_id String, value String) ENGINE = MergeTree ORDER BY (source, stage, position) {lab.STAGED_SETTINGS}")
_, ms = timed(lambda: admin.ok(db, """INSERT INTO ids SELECT 'huge', concat('stage-', leftPad(toString(intDiv(number, 2000)), 4, '0')), number, lower(hex(sipHash128(number))), repeat('v', 200) FROM numbers(2000000)""", seconds=900))
admin.ok(db, 'OPTIMIZE TABLE ids FINAL', seconds=900)
ids_size = admin.ok('default', f"SELECT sum(rows) AS rows, sum(bytes_on_disk) AS bytes FROM system.parts WHERE database = '{db}' AND table = 'ids' AND active FORMAT JSONEachRow").one()
print(f'  2 000 000 messages in 1 000 stages of one source, ids of 32 characters: filled in {ms / 1000:.0f} s, {int(ids_size["bytes"]) / MiB:.0f} MiB on disk')
import hashlib, random
random.seed(5)
times, found = [], []
for attempt in range(5):
    fresh = [hashlib.md5(f'{attempt}-{n}'.encode()).hexdigest() for n in range(4999)]
    known = admin.ok(db, f"SELECT message_id FROM ids WHERE source = 'huge' AND position = {random.randrange(2000000)} FORMAT JSONEachRow").one()['message_id']
    candidates = fresh + ([known] if attempt % 2 == 0 else [hashlib.md5(b'none').hexdigest()])
    table = ('part', 'message_id String', lab.lines([{'message_id': value} for value in candidates]))
    answer, ms = timed(lambda: admin.run(db, "SELECT count() AS n FROM ids WHERE source = 'huge' AND message_id IN (SELECT message_id FROM part) FORMAT JSONEachRow", settings=[('max_threads', '4')], tables=[table], seconds=120))
    assert answer.acknowledged(), (answer.told(), answer.text()[:300])
    times.append(ms); found.append(int(answer.one()['n']))
print(f'  is any of a part\'s 5 000 ids in the session already (the ids sent as external data): {statistics.median(times):.0f} ms (runs {", ".join(f"{t:.0f}" for t in times)}); ids found {found} (one was planted in runs 1, 3, 5)')
times = []
for attempt in range(5):
    known = admin.ok(db, f"SELECT message_id FROM ids WHERE source = 'huge' AND position = {random.randrange(2000000)} FORMAT JSONEachRow").one()['message_id']
    answer, ms = timed(lambda: admin.run(db, "SELECT position FROM ids WHERE source = 'huge' AND message_id = {id:String} FORMAT JSONEachRow", settings=[('max_threads', '4')], parameters=[('id', known)], seconds=120))
    times.append(ms)
print(f'  where a message stands by its id, in that session: {statistics.median(times):.0f} ms (runs {", ".join(f"{t:.0f}" for t in times)})')
print(f'\nload at the end {lab.load()}')
lab.drop_database(admin, db)
