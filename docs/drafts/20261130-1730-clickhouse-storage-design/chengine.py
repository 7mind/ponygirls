"""Shared helpers of experiments 20 and 21: raw HTTP exchanges with the ClickHouse server that
nix/tests/with-owned-clickhouse.py owns, and the statements of shared/clickhouse-runtime as that engine framed them at
commit 9829b1f7, before it sent a query id and the settings these experiments led to (copies of Units.scala and
ClickHouseClient.scala of that commit; `SENT_SINCE` is what it sends beside them now).

Every request travels on a connection of its own with `Connection: close`; the head of the answer is kept as it came.
"""
import json
import os
import re
import socket
import urllib.parse
import uuid

URL = urllib.parse.urlparse(os.environ['CLICKHOUSE_TEST_URL'])
USER = os.environ['CLICKHOUSE_TEST_USER']
PASSWORD_FILE = os.environ.get('CLICKHOUSE_TEST_PASSWORD_FILE')
# The fixture's interlock, as the suites keep it: only the server the marker names.
with open(os.path.join(os.environ['PONYGIRLS_OWNED_CLICKHOUSE_ROOT'], '.owned-test-only')) as marker:
    assert marker.read().strip() == 'ponygirls-owned-clickhouse-test-v1 ' + os.environ['CLICKHOUSE_TEST_URL'], 'not the owned server'

TIMEOUT = 60
OVERFLOW = ['timeout_overflow_mode', 'timeout_overflow_mode_leaf', 'read_overflow_mode', 'read_overflow_mode_leaf', 'result_overflow_mode',
            'group_by_overflow_mode', 'sort_overflow_mode', 'set_overflow_mode', 'join_overflow_mode', 'transfer_overflow_mode', 'distinct_overflow_mode']
# What the engine sends with every statement since slice S2-E2 (ClickHouseClient.AsWritten), with a commit and a staged
# INSERT (Statements.Deduplicated), and with a commit (Statements.OneBlock).
SENT_SINCE = [
    ('use_query_cache', '0'), ('run_query_in_background', '0'), ('http_response_headers', '{}'),
    ('format', ''), ('input_format', ''), ('output_format', ''), ('output_format_json_array_of_rows', '0'), ('framing_output_format', 'None'), ('compression', ''),
    ('empty_result_for_aggregation_by_empty_set', '0'), ('aggregate_functions_null_for_empty', '0'),
    ('limit', '0'), ('offset', '0'), ('order', ''), ('sort', ''), ('select', ''), ('additional_result_filter', ''), ('additional_table_filters', '{}'),
    ('implicit_table_at_top_level', ''), ('data_type_default_nullable', '0')]
DEDUPLICATED_SINCE = [('deduplicate_insert', 'enable')]
ONE_BLOCK_SINCE = [('max_insert_block_size', '1048449'), ('max_insert_block_size_bytes', '0'), ('min_insert_block_size_rows', '1048449'),
                   ('min_insert_block_size_bytes', '268402944'), ('use_strict_insert_block_limits', '0')]


def common(database):
    """What ClickHouseClient sent with every statement at 9829b1f7."""
    return [('database', database), ('wait_end_of_query', '1'), ('max_execution_time', '20'), ('async_insert', '0')] + [(name, 'throw') for name in OVERFLOW]


class Answer:
    def __init__(self, raw):
        head, _, rest = raw.partition(b'\r\n\r\n')
        lines = head.decode('iso-8859-1').split('\r\n')
        self.raw_head = head.decode('iso-8859-1')
        self.status = int(lines[0].split(' ')[1])
        self.headers = [tuple(part.strip() for part in line.split(':', 1)) for line in lines[1:]]
        # True when a chunked body ended without its last chunk: the server cut the answer.
        self.cut = False
        if (self.header('Transfer-Encoding') or '').lower() == 'chunked':
            body = b''
            while True:
                size_line, separator, rest = rest.partition(b'\r\n')
                if not separator or not size_line.strip():
                    self.cut = True
                    break
                size = int(size_line.split(b';')[0], 16)
                if size == 0: break
                body += rest[:size]
                rest = rest[size + 2:]
            self.body = body
        else:
            self.body = rest

    def header(self, name):
        for key, value in self.headers:
            if key.lower() == name.lower(): return value
        return None

    def text(self):
        return self.body.decode('utf-8', 'replace')

    def exception(self):
        return self.header('X-ClickHouse-Exception-Code')

    def told(self):
        """The status and, if the answer carries one, the exception code."""
        return f'{self.status}' + (f'/{self.exception()}' if self.exception() else '')

    def acknowledged(self):
        return self.status == 200 and not self.exception()


def send(params, body, content_type, user):
    query = '&'.join(urllib.parse.quote(name, safe='') + '=' + urllib.parse.quote(value, safe='') for name, value in params)
    lines = [f'POST /?{query} HTTP/1.1', f'Host: {URL.hostname}:{URL.port}', f'X-ClickHouse-User: {user or USER}', f'Content-Length: {len(body)}', 'Connection: close']
    # The fixture's throwaway password (Docker only); a user an experiment made has none.
    if PASSWORD_FILE and user is None:
        with open(PASSWORD_FILE) as password: lines.append('X-ClickHouse-Key: ' + password.read().strip())
    if content_type: lines.append('Content-Type: ' + content_type)
    with socket.create_connection((URL.hostname, URL.port), timeout=TIMEOUT) as connection:
        connection.sendall(('\r\n'.join(lines) + '\r\n\r\n').encode('iso-8859-1') + body)
        raw = b''
        while True:
            part = connection.recv(65536)
            if not part: break
            raw += part
    return Answer(raw)


def run(database, text, settings=(), parameters=(), rows=None, tables=None, user=None, base=None):
    """A statement as ClickHouseClient frames it: alone in the body; with rows (the text in the query string); or with
    external tables (multipart). `base` replaces what travels with every statement."""
    query = list(base if base is not None else common(database)) + list(settings) + [('param_' + name, value) for name, value in parameters]
    if tables:
        boundary = 'ponygirls-clickhouse-external-data'
        body, named = b'', []
        for name, structure, lines in tables:
            body += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"; filename="{name}"\r\n\r\n'.encode() + lines + b'\r\n'
            named += [(name + '_structure', structure), (name + '_format', 'JSONEachRow')]
        body += f'--{boundary}--\r\n'.encode()
        return send([('query', text)] + named + query, body, 'multipart/form-data; boundary=' + boundary, user)
    if rows is not None: return send([('query', text)] + query, rows, None, user)
    return send(query, text.encode(), None, user)


def lines(*objects):
    return ''.join(json.dumps(item, separators=(',', ':')) + '\n' for item in objects).encode()


def slot_key(slot): return '%020d' % slot


def instant(millis): return '%010d.%03d' % (millis // 1000, millis % 1000)


FOREVER = 9999999999999


def block(slot, prev, commit_id, writer, issued_at, valid_until, void=0, changes=()):
    """Rows.block: the header and one line for each changed row (kind, key, deleted, body)."""
    def line(kind, key, deleted, body):
        return {'seq': slot, 'kind': kind, 'key': key, 'deleted': deleted, 'body': body, 's1': '', 's2': '', 'n1': 0, 'n2': 0, 't1': '0000000000.000000',
                'a1': [], 'a2': [], 'commit_id': commit_id, 'prev': prev, 'void': void, 'writer': writer, 'issued_at': instant(issued_at), 'valid_until': instant(valid_until)}
    return lines(line('commit', slot_key(slot), 0, ''), *[line(*change) for change in changes])


def commit_settings(slot): return [('insert_deduplication_token', f'slot-{slot}'), ('insert_deduplicate', '1'), ('max_threads', '1'), ('max_insert_threads', '1')]


def stage_settings(stage): return [('insert_deduplication_token', stage + '/1'), ('insert_deduplicate', '1'), ('max_threads', '1'), ('max_insert_threads', '1')]


POINT = [('max_threads', '1')]
COMMIT = 'INSERT INTO control FORMAT JSONEachRow'
REGISTER = 'INSERT INTO incarnation FORMAT JSONEachRow'
STAGE = 'INSERT INTO head_chunks FORMAT JSONEachRow'
INCARNATION = "CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0"


def control(database, stale=60):
    return f"""CREATE TABLE IF NOT EXISTS control(
  seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
  s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
  CONSTRAINT registered CHECK joinGet('{database}.incarnation', 'ok', writer) = 1,
  CONSTRAINT not_stale CHECK issued_at >= now64(3) - INTERVAL {stale} SECOND,
  CONSTRAINT lease CHECK valid_until >= now64(3))
ENGINE = MergeTree ORDER BY (kind, key, seq)
SETTINGS non_replicated_deduplication_window = 100000, fsync_after_insert = 1, fsync_part_directory = 1,
         enable_block_number_column = 1, enable_block_offset_column = 1"""


STAGED = ("CREATE TABLE IF NOT EXISTS head_chunks(namespace String, source String, stage String, ordinal UInt32, chunk_id String, body String, "
          "INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body))) ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) "
          "SETTINGS non_replicated_deduplication_window = 10000, fsync_after_insert = 1, fsync_part_directory = 1")
HEAD_AND_STAMP = "SELECT ifNull((SELECT seq FROM control WHERE kind = 'commit' ORDER BY key DESC LIMIT 1), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow"
STAMP = "SELECT toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow"
SLOT = "SELECT groupArray(commit_id) AS holders FROM control WHERE kind = 'commit' AND key = {key:String} FORMAT JSONEachRow"
HEADERS = ("SELECT arrayMap(link -> link.1, links) AS slots, arrayMap(link -> link.2, links) AS prevs FROM (SELECT arraySort(groupArray((seq, prev))) AS links FROM ("
           "SELECT seq, prev FROM control WHERE kind = 'commit' AND key > {after:String} AND key <= {head:String} ORDER BY key ASC LIMIT {limit:UInt64})) FORMAT JSONEachRow")
ALIVE = "(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({deadline:Int64}), 'snapshot-expired')) = 0"
VERSION = "seq, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2"
OWN = "seq, key, deleted, body, s1, s2, n1, n2, t1, a1, a2"
POINT_READ = f"SELECT {VERSION} FROM control WHERE kind = {{kind:String}} AND key = {{key:String}} AND seq <= {{head:UInt64}} AND {ALIVE} ORDER BY seq DESC LIMIT 1 FORMAT JSONEachRow"
OVERLAY = "seq UInt64, key String, deleted UInt8, body String, s1 String, s2 String, n1 Int64, n2 Int64, t1 Int64, a1 Array(String), a2 Array(String)"
STAGED_READ = ("SELECT ordinal, chunk_id, body FROM head_chunks WHERE namespace = {namespace:String} AND source = {source:String} AND stage = {stage:String} "
               f"AND ordinal >= {{from:UInt32}} AND {ALIVE} ORDER BY ordinal ASC LIMIT {{limit:UInt64}} FORMAT JSONEachRow")


def range_read(own):
    keys = "startsWith(key, {prefix:String})"
    committed = f"SELECT {VERSION} FROM control WHERE kind = {{kind:String}} AND {keys} AND seq <= {{head:UInt64}} AND {ALIVE}"
    versions = committed if not own else f"{committed} UNION ALL SELECT {OWN} FROM overlay WHERE {keys}"
    return (f"SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM (SELECT * FROM ({versions}) ORDER BY key ASC, seq DESC LIMIT 1 BY key) "
            "WHERE deleted = 0 ORDER BY key ASC LIMIT {limit:UInt64} FORMAT JSONEachRow")


def snapshot_select(text, own=False):
    """Statements.select with one declared table, `items`."""
    keys = "startsWith(key, {snapshot_prefix_0:String})"
    alive = "(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({snapshot_deadline:Int64}), 'snapshot-expired')) = 0"
    committed = f"SELECT {VERSION} FROM control WHERE kind = {{snapshot_kind_0:String}} AND {keys} AND seq <= {{snapshot_head:UInt64}} AND {alive}"
    versions = committed if not own else f"{committed} UNION ALL SELECT {OWN} FROM snapshot_own_0 WHERE {keys}"
    state = ("SELECT key, newest.1 AS body, newest.2 AS s1, newest.3 AS s2, newest.4 AS n1, newest.5 AS n2, newest.6 AS t1, newest.7 AS a1, newest.8 AS a2 "
             f"FROM (SELECT key, argMax((body, s1, s2, n1, n2, t1, a1, a2, deleted), seq) AS newest FROM ({versions}) GROUP BY key) WHERE newest.9 = 0")
    return f"WITH items AS ({state}) {text} FORMAT JSONEachRow"


def overlay(seq, *changes):
    return lines(*[{'seq': seq, 'key': key, 'deleted': deleted, 'body': body, 's1': '', 's2': '', 'n1': 0, 'n2': 0, 't1': 0, 'a1': [], 'a2': []} for key, deleted, body in changes])


def fresh_database():
    name = 'ponygirls_exp_' + uuid.uuid4().hex
    answer = run('default', f'CREATE DATABASE {name}')
    assert answer.acknowledged(), answer.text()
    return name


def drop_database(name):
    try: run('default', f'DROP DATABASE IF EXISTS {name} SYNC')
    except OSError: pass


def now(database):
    answer = run(database, STAMP, POINT)
    assert answer.acknowledged(), answer.text()
    return json.loads(answer.text())['stamp']


def staged_rows(stage, count=3):
    return lines(*[{'namespace': 'ns', 'source': 's', 'stage': stage, 'ordinal': n, 'chunk_id': f'c{n}', 'body': f'passage {n}'} for n in range(count)])


def prepare(database, stale=60):
    """The tables, a registered writer `w`, and a log of three slots: items a, b and c and a head that names a stage of
    three staged rows; a second version of a; c deleted. Returns the server's clock at the start."""
    for text in (INCARNATION, control(database, stale), STAGED):
        assert run(database, text).acknowledged()
    assert run(database, REGISTER, rows=lines({'session': 'w', 'ok': 1})).acknowledged()
    stamp = now(database)
    units = [[('item', 'a', 0, 'a1'), ('item', 'b', 0, 'b1'), ('item', 'c', 0, 'c1'), ('head', 's', 0, 'stage-1')], [('item', 'a', 0, 'a2')], [('item', 'c', 1, '')]]
    for slot, changes in enumerate(units, start=1):
        assert run(database, COMMIT, commit_settings(slot), rows=block(slot, slot - 1, f'c{slot}', 'w', stamp, FOREVER, changes=changes)).acknowledged()
    assert run(database, STAGE, stage_settings('stage-1'), rows=staged_rows('stage-1')).acknowledged()
    return stamp


def reads(stamp):
    """(label, arguments of `run`): every read of the engine as it frames it, against the state of `prepare` (head 3)."""
    deadline = str(stamp + 3600000)
    snapshot = [('head', '3'), ('deadline', deadline)]
    ranged = [('kind', 'item'), ('prefix', ''), ('limit', '100')] + snapshot
    selecting = [('snapshot_prefix_0', ''), ('snapshot_head', '3'), ('snapshot_deadline', deadline)]
    items = selecting + [('snapshot_kind_0', 'item')]
    staged = [('namespace', 'ns'), ('source', 's'), ('from', '0'), ('limit', '10'), ('deadline', deadline)]
    own = overlay(4, ('a', 1, ''), ('d', 0, 'own'))
    readonly = [('readonly', '2')]
    return [
        ('opening read: head and stamp', dict(text=HEAD_AND_STAMP, settings=POINT)),
        ('stamp of the close', dict(text=STAMP, settings=POINT)),
        ('slot read, a held slot', dict(text=SLOT, settings=POINT, parameters=[('key', slot_key(1))])),
        ('slot read, an empty slot', dict(text=SLOT, settings=POINT, parameters=[('key', slot_key(9))])),
        ('chain page, three headers', dict(text=HEADERS, settings=POINT, parameters=[('after', ''), ('head', slot_key(3)), ('limit', '10000')])),
        ('chain page, a full page of two', dict(text=HEADERS, settings=POINT, parameters=[('after', ''), ('head', slot_key(3)), ('limit', '2')])),
        ('chain page, no header', dict(text=HEADERS, settings=POINT, parameters=[('after', slot_key(3)), ('head', slot_key(3)), ('limit', '10000')])),
        ('point read, found', dict(text=POINT_READ, settings=POINT, parameters=[('kind', 'item'), ('key', 'a')] + snapshot)),
        ('point read, deleted', dict(text=POINT_READ, settings=POINT, parameters=[('kind', 'item'), ('key', 'c')] + snapshot)),
        ('point read, no row', dict(text=POINT_READ, settings=POINT, parameters=[('kind', 'item'), ('key', 'missing')] + snapshot)),
        ('range read', dict(text=range_read(False), parameters=ranged)),
        ('range read with own rows', dict(text=range_read(True), parameters=ranged, tables=[('overlay', OVERLAY, own)])),
        ('range read, no row', dict(text=range_read(False), parameters=[('kind', 'none'), ('prefix', ''), ('limit', '100')] + snapshot)),
        ('staged read', dict(text=STAGED_READ, parameters=staged + [('stage', 'stage-1')])),
        ('staged read, no row', dict(text=STAGED_READ, parameters=staged + [('stage', 'another')])),
        ("adapter's statement: count, sum, groupArray", dict(text=snapshot_select('SELECT count() AS items, sum(n1) AS total, arraySort(groupArray(key)) AS keys FROM items'),
            settings=readonly, parameters=items)),
        ("adapter's statement: aggregates over no row", dict(text=snapshot_select("SELECT count() AS items, sum(n1) AS total, max(body) AS last, groupArray(key) AS keys FROM items WHERE body = 'nothing'"),
            settings=readonly, parameters=items)),
        ("adapter's statement with own rows", dict(text=snapshot_select('SELECT key, body, n1, t1, a1 FROM items ORDER BY key', own=True), settings=readonly, parameters=items,
            tables=[('snapshot_own_0', OVERLAY, own)])),
        ("adapter's statement over staged rows", dict(text=snapshot_select("SELECT source, count() AS chunks FROM head_chunks WHERE namespace = 'ns' AND (source, stage) IN (SELECT key, body FROM items) "
            "GROUP BY source ORDER BY source"), settings=readonly, parameters=selecting + [('snapshot_kind_0', 'head')])),
    ]


def normal(text):
    """An answer without the server's clock."""
    return re.sub(r'"stamp":"?\d+"?', '"stamp":0', text)
