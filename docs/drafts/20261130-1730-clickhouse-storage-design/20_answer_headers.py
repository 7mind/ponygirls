#!/usr/bin/env python3
"""Question: by which of its own headers can a client tell ClickHouse's answer to a statement from a 200 that something
before the server sent, and does the server name the query id the client chose?

The engine of shared/clickhouse-runtime took "a 200 with an empty body" for the acknowledgement of an `INSERT`. A proxy
that answers a commit so without passing it on leaves the slot's token unused on the server, and the writer, which finds
the slot empty, commits in the next one from the same head (third review of the engine, ADV-1).

Every statement kind the engine sends, framed as it frames them, under: the settings it sent at 9829b1f7; a `query_id`
of the client's; `send_progress_in_http_headers` off and on; `wait_end_of_query` off (which the engine never sends); and,
for an adapter's statement, `readonly = 2`. Then the same on one kept connection, as the JDK client holds one.

Expected: `X-ClickHouse-Query-Id` on every 200 without an exception code and on every refusal by a constraint, and equal
to the id the client sent.
Like experiment 19 it takes its server from the fixture of the implementation:
  python3 nix/tests/with-owned-clickhouse.py python3 docs/drafts/20261130-1730-clickhouse-storage-design/20_answer_headers.py [--raw]
`--raw` prints the head of every answer as it came.
"""
import json
import socket
import sys
import urllib.parse
import uuid

import chengine as ch

RAW = '--raw' in sys.argv[1:]
CANDIDATES = {'X-ClickHouse-Query-Id': 'Q', 'X-ClickHouse-Summary': 'S', 'X-ClickHouse-Server-Display-Name': 'D', 'X-ClickHouse-Format': 'F', 'X-ClickHouse-Timezone': 'T'}
ASKED = 'asked-' + uuid.uuid4().hex


def sequence(database, variant):
    """Every statement kind of the engine, in an order in which each meets the state it is named for: (kind, answer)."""
    def go(text, settings=(), **more):
        return ch.run(database, text, settings, base=variant(ch.common(database)), **more)
    yield 'DDL: CREATE TABLE incarnation, absent', go(ch.INCARNATION)
    yield 'DDL: CREATE TABLE incarnation, present', go(ch.INCARNATION)
    yield 'DDL: CREATE TABLE control, absent', go(ch.control(database))
    yield 'DDL: CREATE TABLE control, present', go(ch.control(database))
    yield 'DDL: CREATE TABLE of a staged table', go(ch.STAGED)
    yield 'INSERT: registration', go(ch.REGISTER, rows=ch.lines({'session': 'w', 'ok': 1}))
    yield 'SELECT: head and stamp, empty log', go(ch.HEAD_AND_STAMP, ch.POINT)
    stamp = ch.now(database)
    yield 'INSERT: commit, lands', go(ch.COMMIT, ch.commit_settings(1), rows=ch.block(1, 0, 'c1', 'w', stamp, ch.FOREVER, changes=[('item', 'a', 0, 'x'), ('item', 'b', 0, 'y')]))
    yield 'SELECT: slot, held', go(ch.SLOT, ch.POINT, parameters=[('key', ch.slot_key(1))])
    yield 'INSERT: commit, token used (dropped)', go(ch.COMMIT, ch.commit_settings(1), rows=ch.block(1, 0, 'c1-other', 'w', stamp, ch.FOREVER, changes=[('item', 'a', 0, 'z')]))
    yield 'SELECT: slot, empty', go(ch.SLOT, ch.POINT, parameters=[('key', ch.slot_key(2))])
    yield 'SELECT: chain page, one header', go(ch.HEADERS, ch.POINT, parameters=[('after', ''), ('head', ch.slot_key(1)), ('limit', '10000')])
    yield 'SELECT: chain page, no header', go(ch.HEADERS, ch.POINT, parameters=[('after', ch.slot_key(1)), ('head', ch.slot_key(1)), ('limit', '10000')])
    yield 'SELECT: stamp', go(ch.STAMP, ch.POINT)
    snapshot = [('head', '1'), ('deadline', str(stamp + 60000))]
    yield 'SELECT: point read, found', go(ch.POINT_READ, ch.POINT, parameters=[('kind', 'item'), ('key', 'a')] + snapshot)
    yield 'SELECT: point read, no row', go(ch.POINT_READ, ch.POINT, parameters=[('kind', 'item'), ('key', 'missing')] + snapshot)
    ranged = [('kind', 'item'), ('prefix', ''), ('limit', '100')] + snapshot
    own = ch.overlay(2, ('a', 1, ''), ('c', 0, 'own'))
    yield 'SELECT: range read', go(ch.range_read(False), parameters=ranged)
    yield 'SELECT: range read with own rows (external data)', go(ch.range_read(True), parameters=ranged, tables=[('overlay', ch.OVERLAY, own)])
    yield 'SELECT: range read, no row', go(ch.range_read(False), parameters=[('kind', 'none'), ('prefix', ''), ('limit', '100')] + snapshot)
    yield 'INSERT: staged', go(ch.STAGE, ch.stage_settings('stage-1'), rows=ch.staged_rows('stage-1'))
    staged = [('namespace', 'ns'), ('source', 's'), ('from', '0'), ('limit', '10'), ('deadline', str(stamp + 60000))]
    yield 'SELECT: staged read', go(ch.STAGED_READ, parameters=staged + [('stage', 'stage-1')])
    yield 'SELECT: staged read, no row', go(ch.STAGED_READ, parameters=staged + [('stage', 'another')])
    selecting = [('snapshot_kind_0', 'item'), ('snapshot_prefix_0', ''), ('snapshot_head', '1'), ('snapshot_deadline', str(stamp + 60000))]
    yield "SELECT: adapter's statement, readonly = 2", go(ch.snapshot_select('SELECT count() AS items, arraySort(groupArray(key)) AS keys FROM items'), [('readonly', '2')], parameters=selecting)
    yield "SELECT: adapter's statement with own rows, readonly = 2", go(ch.snapshot_select('SELECT key, body FROM items ORDER BY key', own=True), [('readonly', '2')], parameters=selecting,
        tables=[('snapshot_own_0', ch.OVERLAY, own)])
    yield "SELECT: adapter's statement, readonly = 2, no row", go(ch.snapshot_select("SELECT key FROM items WHERE body = 'nothing'"), [('readonly', '2')], parameters=selecting)
    yield 'INSERT: void header', go(ch.COMMIT, ch.commit_settings(2), rows=ch.block(2, 1, 'c2/void', 'w', ch.now(database), ch.FOREVER, void=1))
    # Answers that are not an acknowledgement.
    fresh = ch.now(database)
    yield 'refused `registered`', go(ch.COMMIT, ch.commit_settings(3), rows=ch.block(3, 2, 'c3', 'nobody', fresh, ch.FOREVER))
    yield 'refused `not_stale`', go(ch.COMMIT, ch.commit_settings(3), rows=ch.block(3, 2, 'c3', 'w', fresh - 61000, ch.FOREVER))
    yield 'refused `lease`', go(ch.COMMIT, ch.commit_settings(3), rows=ch.block(3, 2, 'c3', 'w', fresh, fresh - 1))
    yield 'error: snapshot deadline passed', go(ch.POINT_READ, ch.POINT, parameters=[('kind', 'item'), ('key', 'a'), ('head', '1'), ('deadline', str(fresh - 1))])
    yield 'error: syntax', go('SELECT nonsense( FROM control FORMAT JSONEachRow')
    yield 'error: unknown table', go('SELECT x FROM absent_table FORMAT JSONEachRow')
    yield 'error: unknown setting', go(ch.STAMP, [('no_such_setting_of_clickhouse', '1')])
    yield 'error: late in a SELECT', go("SELECT throwIf(number = 500000, 'late') FROM numbers(1000000) FORMAT JSONEachRow", [('max_block_size', '1000')])
    yield 'error: server execution bound', go('SELECT sleepEachRow(1) FROM numbers(5) FORMAT JSONEachRow', [('max_execution_time', '1'), ('max_block_size', '1')])


def kept(requests):
    """Several requests on one kept connection (HTTP/1.1 without `Connection: close`): each answer read by its framing."""
    answers = []
    with socket.create_connection((ch.URL.hostname, ch.URL.port), timeout=60) as connection:
        reader = connection.makefile('rb')
        for params, body in requests:
            query = '&'.join(urllib.parse.quote(name, safe='') + '=' + urllib.parse.quote(value, safe='') for name, value in params)
            head = [f'POST /?{query} HTTP/1.1', f'Host: {ch.URL.hostname}:{ch.URL.port}', f'X-ClickHouse-User: {ch.USER}', f'Content-Length: {len(body)}']
            if ch.PASSWORD_FILE:
                with open(ch.PASSWORD_FILE) as password: head.append('X-ClickHouse-Key: ' + password.read().strip())
            connection.sendall(('\r\n'.join(head) + '\r\n\r\n').encode('iso-8859-1') + body)
            raw = b''
            while not raw.endswith(b'\r\n\r\n'): raw += reader.readline()
            framing = {line.split(':', 1)[0].lower(): line.split(':', 1)[1].strip() for line in raw.decode('iso-8859-1').split('\r\n')[1:] if ':' in line}
            if framing.get('transfer-encoding', '').lower() == 'chunked':
                while True:
                    size_line = reader.readline()
                    raw += size_line
                    size = int(size_line.split(b';')[0], 16)
                    raw += reader.read(size + 2)
                    if size == 0: break
            else:
                raw += reader.read(int(framing.get('content-length', '0')))
            answers.append(ch.Answer(raw))
    return answers


def replace(name, value): return lambda base: [(key, value if key == name else old) for key, old in base]


def add(*pairs): return lambda base: list(base) + list(pairs)


PROGRESS = [('send_progress_in_http_headers', '1'), ('http_headers_progress_interval_ms', '1')]
VARIANTS = [
    ('as sent at 9829b1f7', lambda base: base),
    ('with query_id', add(('query_id', ASKED))),
    ('progress headers off', add(('send_progress_in_http_headers', '0'))),
    ('progress headers on', add(*PROGRESS)),
    ('wait_end_of_query = 0', replace('wait_end_of_query', '0')),
    ('wait_end_of_query = 0, progress headers on', lambda base: replace('wait_end_of_query', '0')(base) + PROGRESS),
]

server = json.loads(ch.run('default', 'SELECT version() AS version FORMAT JSONEachRow').text())
print(f"ClickHouse {server['version']}")
table, kinds = {}, []
for label, variant in VARIANTS:
    database = ch.fresh_database()
    try:
        for kind, answer in sequence(database, variant):
            if kind not in kinds: kinds.append(kind)
            table[(kind, label)] = answer
            if RAW: print(f'=== [{label}] {kind}\n{answer.raw_head}\n--- body ({len(answer.body)} bytes{", cut" if answer.cut else ""}): {answer.text()[:200]!r}')
    finally:
        ch.drop_database(database)

database = ch.fresh_database()
try:
    stamp = ch.prepare(database)
    base = ch.common(database)
    asked = [f'{ASKED}-kept-{index}' for index in range(4)]
    on_one = kept([
        ([('query', ch.REGISTER), ('query_id', asked[0])] + base, ch.lines({'session': 'kept', 'ok': 1})),
        ([('query', ch.COMMIT), ('query_id', asked[1])] + base + ch.commit_settings(4), ch.block(4, 3, 'c4', 'kept', ch.now(database), ch.FOREVER)),
        ([('query_id', asked[2])] + base + ch.POINT + [('param_key', ch.slot_key(4))], ch.SLOT.encode()),
        ([('query_id', asked[3])] + base, b'CREATE TABLE IF NOT EXISTS kept(x UInt8) ENGINE = MergeTree ORDER BY x'),
    ])
    if RAW:
        for index, answer in enumerate(on_one): print(f'=== [one kept connection] request {index + 1}\n{answer.raw_head}')
finally:
    ch.drop_database(database)

print()
print('Q X-ClickHouse-Query-Id (q: not the id the client sent, in the column "with query_id"), S X-ClickHouse-Summary, D X-ClickHouse-Server-Display-Name,')
print('F X-ClickHouse-Format, T X-ClickHouse-Timezone; after the status, the exception code if the answer carries one.')
print()
print('| Statement | ' + ' | '.join(label for label, _ in VARIANTS) + ' |')
print('|---|' + '---|' * len(VARIANTS))
for kind in kinds:
    cells = []
    for label, _ in VARIANTS:
        answer = table[(kind, label)]
        marks = [('q' if name == 'X-ClickHouse-Query-Id' and label == 'with query_id' and answer.header(name) != ASKED else mark) for name, mark in CANDIDATES.items() if answer.header(name) is not None]
        cells.append(f'{answer.told()} {"".join(marks)}{" (body cut)" if answer.cut else ""}')
    print(f'| {kind} | ' + ' | '.join(cells) + ' |')
print()
acknowledged = [(key, answer) for key, answer in table.items() if answer.acknowledged()]
for name in CANDIDATES:
    missing = sorted({kind for (kind, _), answer in acknowledged if answer.header(name) is None})
    print(f'{name}: on {sum(1 for _, answer in acknowledged if answer.header(name) is not None)} of {len(acknowledged)} answers with status 200 and no exception code' +
          (f'; not on {len(missing)} statement kinds (every INSERT and DDL)' if missing else ''))
echoing = [kind for kind in kinds if table[(kind, 'with query_id')].header('X-ClickHouse-Query-Id') == ASKED]
silent = [kind for kind in kinds if kind not in echoing]
refusals = [kind for kind in kinds if kind.startswith('refused')]
print(f'the query id the client sent is named in the answer to {len(echoing)} of {len(kinds)} statement kinds; not for: {silent}')
print(f'on one kept connection: {[answer.told() for answer in on_one]}, each naming its own id: {[answer.header("X-ClickHouse-Query-Id") for answer in on_one] == asked}')
print('refusals with progress headers on arrive under status: ' + ', '.join(f"{kind} {table[(kind, 'progress headers on')].told()}" for kind in refusals))

ok = (all(answer.header('X-ClickHouse-Query-Id') is not None for _, answer in acknowledged)
      and all(table[(kind, 'with query_id')].header('X-ClickHouse-Query-Id') == ASKED for kind in kinds if table[(kind, 'with query_id')].acknowledged() or kind in refusals)
      and all(table[(kind, label)].exception() == '469' and table[(kind, label)].header('X-ClickHouse-Query-Id') is not None for kind in refusals for label, _ in VARIANTS)
      and [answer.header('X-ClickHouse-Query-Id') for answer in on_one] == asked and all(answer.acknowledged() for answer in on_one))
print()
print('RESULT: ' + ('as expected: every acknowledgement and every refusal names the query id, and it is the id the client sent' if ok else 'NOT as expected'))
sys.exit(0 if ok else 1)
