"""Helpers of the experiments of docs/drafts/20261201-1717-chronicle-clickhouse-design.md (not production code).

The server is the one nix/tests/with-owned-clickhouse.py owns (the flake's nixpkgs build, 26.10.4.207, embedded
configuration, data in a private temporary directory); the marker file is checked as the suites check it. The statements,
the settings sent with each and the tables `incarnation` and `control` are those of shared/clickhouse-runtime as
docs/drafts/20261130-1730-clickhouse-storage-design/chengine.py copied them (Units.scala, ClickHouseClient.scala), with
what the engine sends since slice S2-E2. Unlike chengine.py a `Conn` keeps its connection, as the engine's client does.
"""
import http.client
import json
import os
import statistics
import subprocess
import time
import urllib.parse
import uuid

URL = urllib.parse.urlparse(os.environ['CLICKHOUSE_TEST_URL'])
USER = os.environ['CLICKHOUSE_TEST_USER']
PASSWORD_FILE = os.environ.get('CLICKHOUSE_TEST_PASSWORD_FILE')
CONTROL = os.environ.get('CLICKHOUSE_TEST_CONTROL')
with open(os.path.join(os.environ['PONYGIRLS_OWNED_CLICKHOUSE_ROOT'], '.owned-test-only')) as marker:
    assert marker.read().strip() == 'ponygirls-owned-clickhouse-test-v1 ' + os.environ['CLICKHOUSE_TEST_URL'], 'not the owned server'

OVERFLOW = ['timeout_overflow_mode', 'timeout_overflow_mode_leaf', 'read_overflow_mode', 'read_overflow_mode_leaf', 'result_overflow_mode',
            'group_by_overflow_mode', 'sort_overflow_mode', 'set_overflow_mode', 'join_overflow_mode', 'transfer_overflow_mode', 'distinct_overflow_mode']
AS_WRITTEN = [
    ('use_query_cache', '0'), ('run_query_in_background', '0'), ('http_response_headers', '{}'),
    ('format', ''), ('input_format', ''), ('output_format', ''), ('output_format_json_array_of_rows', '0'), ('framing_output_format', 'None'), ('compression', ''),
    ('empty_result_for_aggregation_by_empty_set', '0'), ('aggregate_functions_null_for_empty', '0'),
    ('limit', '0'), ('offset', '0'), ('order', ''), ('sort', ''), ('select', ''), ('additional_result_filter', ''), ('additional_table_filters', '{}'),
    ('implicit_table_at_top_level', ''), ('data_type_default_nullable', '0')]
DEDUPLICATED = [('insert_deduplicate', '1'), ('deduplicate_insert', 'enable')]
ONE_BLOCK = [('max_insert_block_size', '1048449'), ('max_insert_block_size_bytes', '0'), ('min_insert_block_size_rows', '1048449'),
             ('min_insert_block_size_bytes', '268402944'), ('use_strict_insert_block_limits', '0')]
ONE_THREAD = [('max_threads', '1'), ('max_insert_threads', '1')]
POINT = [('max_threads', '1')]
FOREVER = 9999999999999


# Settings a script adds to every statement it sends, beyond the engine's. The server's query condition cache
# (`use_query_condition_cache`, on by default in 26.10.4.207) remembers, for a part and a condition, the granules that
# hold no matching row; a script that repeats one statement to take a median measures that cache from its second run on,
# so such a script appends ('use_query_condition_cache', '0') here. The engine does not send the setting.
EXTRA = []


def common(database, seconds=20):
    return [('database', database), ('wait_end_of_query', '1'), ('max_execution_time', str(seconds)), ('async_insert', '0')] + [(name, 'throw') for name in OVERFLOW] + AS_WRITTEN + EXTRA


class Answer:
    def __init__(self, status, headers, body):
        self.status, self.headers, self.body = status, headers, body

    def exception(self): return self.headers.get('x-clickhouse-exception-code')
    def acknowledged(self): return self.status == 200 and not self.exception()
    def text(self): return self.body.decode('utf-8', 'replace')
    def told(self): return f'{self.status}' + (f'/{self.exception()}' if self.exception() else '')
    def rows(self): return [json.loads(line) for line in self.text().splitlines() if line]
    def one(self):
        rows = self.rows()
        assert len(rows) == 1, (self.told(), self.text()[:400])
        return rows[0]


class Lost(Exception):
    """No complete answer: the outcome of the statement is unknown."""


class Conn:
    """One kept connection to the owned server; every statement a POST under a query id of its own."""
    def __init__(self, timeout=120):
        self.timeout, self.http, self.last = timeout, None, 0.0

    def send(self, params, body, content_type=None, user=None):
        query = '&'.join(urllib.parse.quote(name, safe='') + '=' + urllib.parse.quote(value, safe='') for name, value in params + [('query_id', uuid.uuid4().hex)])
        headers = {'X-ClickHouse-User': user or USER}
        if PASSWORD_FILE and user is None:
            with open(PASSWORD_FILE) as password: headers['X-ClickHouse-Key'] = password.read().strip()
        if content_type: headers['Content-Type'] = content_type
        # a connection that idled is opened anew before anything is sent (the server closes kept connections): not a repeat
        if self.http is not None and time.monotonic() - self.last > 2.0: self.close()
        self.last = time.monotonic()
        try:
            if self.http is None: self.http = http.client.HTTPConnection(URL.hostname, URL.port, timeout=self.timeout)
            self.http.request('POST', '/?' + query, body=body, headers=headers)
            response = self.http.getresponse()
            return Answer(response.status, {key.lower(): value for key, value in response.getheaders()}, response.read())
        except (OSError, http.client.HTTPException) as error:
            self.close()
            raise Lost(repr(error)) from None

    def close(self):
        if self.http is not None:
            try: self.http.close()
            except OSError: pass
            self.http = None

    def run(self, database, text, settings=(), parameters=(), rows=None, tables=None, user=None, seconds=20):
        """A statement as the engine's client frames it: alone in the body; with rows (the text in the query string); or
        with external tables (multipart)."""
        query = common(database, seconds) + list(settings) + [('param_' + name, value) for name, value in parameters]
        if tables:
            boundary = 'ponygirls-clickhouse-external-data'
            body, named = b'', []
            for name, structure, lines_ in tables:
                body += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"; filename="{name}"\r\n\r\n'.encode() + lines_ + b'\r\n'
                named += [(name + '_structure', structure), (name + '_format', 'JSONEachRow')]
            body += f'--{boundary}--\r\n'.encode()
            return self.send([('query', text)] + named + query, body, 'multipart/form-data; boundary=' + boundary, user)
        if rows is not None: return self.send([('query', text)] + query, rows, None, user)
        return self.send(query, text.encode(), None, user)

    def ok(self, database, text, **kw):
        answer = self.run(database, text, **kw)
        assert answer.acknowledged(), (answer.told(), answer.text()[:600], text[:200])
        return answer


def lines(objects):
    return ''.join(json.dumps(item, separators=(',', ':')) + '\n' for item in objects).encode()


def slot_key(slot): return '%020d' % slot
def instant(millis): return '%010d.%03d' % (millis // 1000, millis % 1000)


INCARNATION = "CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0"
REGISTER = 'INSERT INTO incarnation FORMAT JSONEachRow'
COMMIT = 'INSERT INTO control FORMAT JSONEachRow'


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


STAGED_SETTINGS = "SETTINGS non_replicated_deduplication_window = 10000, fsync_after_insert = 1, fsync_part_directory = 1"
HEAD_AND_STAMP = "SELECT ifNull((SELECT seq FROM control WHERE kind = 'commit' ORDER BY key DESC LIMIT 1), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow"
STAMP = "SELECT toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow"
SLOT = "SELECT groupArray(commit_id) AS holders FROM control WHERE kind = 'commit' AND key = {key:String} FORMAT JSONEachRow"
ALIVE = "(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({deadline:Int64}), 'snapshot-expired')) = 0"
VERSION = "seq, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2"
OWN = "seq, key, deleted, body, s1, s2, n1, n2, t1, a1, a2"
POINT_READ = f"SELECT {VERSION} FROM control WHERE kind = {{kind:String}} AND key = {{key:String}} AND seq <= {{head:UInt64}} AND {ALIVE} ORDER BY seq DESC LIMIT 1 FORMAT JSONEachRow"
OVERLAY = "seq UInt64, key String, deleted UInt8, body String, s1 String, s2 String, n1 Int64, n2 Int64, t1 Int64, a1 Array(String), a2 Array(String)"


def range_read(own=False):
    keys = "startsWith(key, {prefix:String})"
    committed = f"SELECT {VERSION} FROM control WHERE kind = {{kind:String}} AND {keys} AND seq <= {{head:UInt64}} AND {ALIVE}"
    versions = committed if not own else f"{committed} UNION ALL SELECT {OWN} FROM overlay WHERE {keys}"
    return (f"SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM (SELECT * FROM ({versions}) ORDER BY key ASC, seq DESC LIMIT 1 BY key) "
            "WHERE deleted = 0 ORDER BY key ASC LIMIT {limit:UInt64} FORMAT JSONEachRow")


def state_table(index, name):
    """The engine's common table expression for one SnapshotTable (Statements.select): the unit's state of one kind under
    a prefix, newest version per key at or before the head, without deleted keys."""
    keys = f"startsWith(key, {{snapshot_prefix_{index}:String}})"
    alive = "(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({snapshot_deadline:Int64}), 'snapshot-expired')) = 0"
    committed = f"SELECT {VERSION} FROM control WHERE kind = {{snapshot_kind_{index}:String}} AND {keys} AND seq <= {{snapshot_head:UInt64}} AND {alive}"
    return (f"{name} AS (SELECT key, newest.1 AS body, newest.2 AS s1, newest.3 AS s2, newest.4 AS n1, newest.5 AS n2, newest.6 AS t1, newest.7 AS a1, newest.8 AS a2 "
            f"FROM (SELECT key, argMax((body, s1, s2, n1, n2, t1, a1, a2, deleted), seq) AS newest FROM ({committed}) GROUP BY key) WHERE newest.9 = 0)")


def snapshot_select(text, tables):
    """`tables`: [(name, kind, prefix)]. Returns the statement and the parameters of its tables (without head and deadline)."""
    with_ = ', '.join(state_table(index, name) for index, (name, _, _) in enumerate(tables))
    parameters = []
    for index, (_, kind, prefix) in enumerate(tables):
        parameters += [(f'snapshot_kind_{index}', kind), (f'snapshot_prefix_{index}', prefix)]
    return f"WITH {with_} {text} FORMAT JSONEachRow", parameters


def row(seq, kind, key, body='', deleted=0, s1='', s2='', n1=0, n2=0, t1=0, a1=(), a2=(), commit_id='', prev=0, void=0, writer='', issued_at=0, valid_until=FOREVER):
    return {'seq': seq, 'kind': kind, 'key': key, 'deleted': deleted, 'body': body, 's1': s1, 's2': s2, 'n1': n1, 'n2': n2, 't1': '%010d.%06d' % (t1 // 1000000, t1 % 1000000),
            'a1': list(a1), 'a2': list(a2), 'commit_id': commit_id, 'prev': prev, 'void': void, 'writer': writer, 'issued_at': instant(issued_at), 'valid_until': instant(valid_until)}


def block(slot, prev, commit_id, writer, issued_at, valid_until, changes, void=0):
    """Rows.block: the header and one line for each changed row; `changes` are dicts of row()'s arguments but seq."""
    head = dict(commit_id=commit_id, prev=prev, void=void, writer=writer, issued_at=issued_at, valid_until=valid_until)
    return lines([row(slot, 'commit', slot_key(slot), **head)] + [row(slot, **change, **head) for change in changes])


def commit_settings(slot): return [('insert_deduplication_token', f'slot-{slot}')] + DEDUPLICATED + ONE_BLOCK + ONE_THREAD
def stage_settings(token): return [('insert_deduplication_token', token)] + DEDUPLICATED + ONE_THREAD


def fresh_database(conn, prefix='ponygirls_cd_'):
    name = prefix + uuid.uuid4().hex[:16]
    conn.ok('default', f'CREATE DATABASE {name}')
    return name


def drop_database(conn, name):
    try: conn.run('default', f'DROP DATABASE IF EXISTS {name} SYNC', seconds=120)
    except Lost: pass


def create_engine_tables(conn, database, stale=60):
    conn.ok(database, INCARNATION)
    conn.ok(database, control(database, stale))


def register(conn, database):
    session = uuid.uuid4().hex
    conn.ok(database, REGISTER, rows=lines([{'session': session, 'ok': 1}]))
    return session


def bulk(conn, database, writer, slot, prev, stamp, changes):
    """One block of many rows as one committed unit (for filling a store): returns the slot."""
    answer = conn.run(database, COMMIT, commit_settings(slot), rows=block(slot, prev, uuid.uuid4().hex, writer, stamp, FOREVER, changes), seconds=300)
    assert answer.acknowledged(), (answer.told(), answer.text()[:600])
    return slot


def now(conn, database):
    return int(conn.ok(database, STAMP, settings=POINT).one()['stamp'])


def load():
    with open('/proc/loadavg') as source: return source.read().split()[:3]


def control_command(verb):
    assert CONTROL, 'the fixture gave no control command'
    done = subprocess.run([CONTROL, verb], capture_output=True, text=True, timeout=300)
    assert done.returncode == 0, (verb, done.stdout, done.stderr)


def collection_rules(floor, where='1'):
    """The conditions of the two deletes of a collection at `floor` (the design's 3.2), within `where` (a key range).
    First the versions at or below the floor that a newer version at or below the floor supersedes: any subset of them
    may go at any moment. Then, and only then, the tombstones that are the only version of their key at or below the
    floor: a tombstone that went before an older version of its key would let that version be read again."""
    scope = f"kind != 'commit' AND seq <= {floor} AND {where}"
    newest = f"SELECT kind, key, max(seq) FROM control WHERE {scope} GROUP BY kind, key"
    superseded = f"{scope} AND (kind, key, seq) NOT IN ({newest})"
    lone = f"{scope} AND deleted = 1 AND (kind, key, seq) IN ({newest} HAVING count() = 1 AND argMax(deleted, seq) = 1)"
    return superseded, lone


def restart():
    """SIGKILL and a start on the same data. A start that fails is reported with the server's own error lines and tried
    once more."""
    import glob, re
    control_command('kill')
    try:
        control_command('start')
    except AssertionError:
        root = os.environ['PONYGIRLS_OWNED_CLICKHOUSE_ROOT']
        print('  THE START FAILED. The last error lines of the server:')
        for path in glob.glob(os.path.join(root, '**', 'server*.log'), recursive=True):
            with open(path, errors='replace') as log: text = log.read()[-400000:]
            for line in [line[:600] for line in text.splitlines() if re.search(r'<(Error|Fatal|Critical)>', line)][-8:]: print('    ' + line)
        control_command('start')
        print('  a second start succeeded')


class Timer:
    def __init__(self): self.samples = {}
    def add(self, name, seconds): self.samples.setdefault(name, []).append(seconds * 1000)
    def time(self, name, action):
        start = time.perf_counter(); result = action(); self.add(name, time.perf_counter() - start); return result
    def line(self, name):
        values = sorted(self.samples[name]); count = len(values)
        pick = lambda q: values[min(count - 1, int(q * count))]
        return f'{name}: n={count} p50={pick(0.5):.1f} ms p90={pick(0.9):.1f} p99={pick(0.99):.1f} mean={statistics.fmean(values):.1f}'


def quantiles(values):
    values = sorted(values); count = len(values)
    pick = lambda q: values[min(count - 1, int(q * count))]
    return pick(0.5), pick(0.9), pick(0.99), statistics.fmean(values)
