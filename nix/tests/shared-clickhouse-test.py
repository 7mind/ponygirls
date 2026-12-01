#!/usr/bin/env python3
"""The managed ClickHouse provider against its contract, on servers this run owns: nix/clickhouse/provider.py with the
written configuration and the manifest of nix/clickhouse/policy.nix. Only private temporary state roots; no live
endpoint is accepted. Each named case is printed when it holds; the first that does not ends the run.

  CH_LANE       nix/tests/with-provisioned-clickhouse.py (the lane: the provider's server on a private state root)
  CH_PROVIDER   nix/clickhouse/provider.py
  CH_POLICY     the provider's manifest as policy.nix writes it
"""
import hashlib
import http.server
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import uuid


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


lanes = load('lane', os.environ['CH_LANE'])
provider = load('provider', os.environ['CH_PROVIDER'])
MANIFEST = json.loads(Path(os.environ['CH_POLICY']).read_text())
passed = []


def check(name, holds, detail=''):
    if not holds:
        raise AssertionError(f'{name}: {detail}')
    passed.append(name)
    print('ok', name, flush=True)


ACCESS_DENIED = 497
# What ClickHouseClient sends with every statement (shared/clickhouse-runtime, "Settings it relies on"), and what the
# commit adds: the server must take each of them from a key's user.
PINNED = [('wait_end_of_query', '1'), ('max_execution_time', '20'), ('async_insert', '0')] + [(mode, 'throw') for mode in (
    'timeout_overflow_mode', 'timeout_overflow_mode_leaf', 'read_overflow_mode', 'read_overflow_mode_leaf', 'result_overflow_mode',
    'group_by_overflow_mode', 'sort_overflow_mode', 'set_overflow_mode', 'join_overflow_mode', 'transfer_overflow_mode', 'distinct_overflow_mode')] + [
    ('use_query_cache', '0'), ('run_query_in_background', '0'), ('http_response_headers', '{}'), ('format', ''), ('input_format', ''),
    ('output_format', ''), ('output_format_json_array_of_rows', '0'), ('framing_output_format', 'None'), ('compression', ''),
    ('empty_result_for_aggregation_by_empty_set', '0'), ('aggregate_functions_null_for_empty', '0'), ('limit', '0'), ('offset', '0'),
    ('order', ''), ('sort', ''), ('select', ''), ('additional_result_filter', ''), ('additional_table_filters', '{}'),
    ('implicit_table_at_top_level', ''), ('data_type_default_nullable', '0')]
COMMIT = [('insert_deduplicate', '1'), ('deduplicate_insert', 'enable'), ('max_insert_block_size', '1048450'), ('max_insert_block_size_bytes', '0'),
    ('min_insert_block_size_rows', '1048450'), ('min_insert_block_size_bytes', '268435457'), ('use_strict_insert_block_limits', '0'),
    ('max_threads', '1'), ('max_insert_threads', '1')]
INCARNATION = 'CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0'
OPENING = "SELECT ifNull((SELECT seq FROM control WHERE kind = 'commit' ORDER BY key DESC LIMIT 1), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow"


def control(database):
    return f'''CREATE TABLE IF NOT EXISTS control(
  seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
  s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
  CONSTRAINT registered CHECK joinGet('{database}.incarnation', 'ok', writer) = 1,
  CONSTRAINT not_stale CHECK issued_at >= now64(3) - INTERVAL 60 SECOND,
  CONSTRAINT lease CHECK valid_until >= now64(3))
ENGINE = MergeTree ORDER BY (kind, key, seq)
SETTINGS non_replicated_deduplication_window = 100000, fsync_after_insert = 1, fsync_part_directory = 1,
         enable_block_number_column = 1, enable_block_offset_column = 1'''


class Units:
    """The storage engine's statements, as it frames them, for one key: enough of them to find which privilege each
    needs. The engine itself runs in the provisioned lane's JVM suite (haystack/scripts/test-clickhouse-provisioned.sh)."""
    def __init__(self, lane, key):
        self.lane, self.key = lane, key
        self.database = lane.config['databases'][key]['name']
        self.session = str(uuid.uuid4())

    def send(self, statement, settings=(), body=None):
        return self.lane.as_key(self.key, statement, settings=[('query_id', str(uuid.uuid4()))] + PINNED + list(settings), body=body)

    def tables(self):
        return [self.send(INCARNATION), self.send(control(self.database))]

    def register(self):
        return self.send('INSERT INTO incarnation FORMAT JSONEachRow', body=(json.dumps({'session': self.session, 'ok': 1}) + '\n').encode())

    def opening(self):
        return self.send(OPENING, [('max_threads', '1')])

    def commit(self, body):
        """One unit: the opening read, then a block of a header and one row under the slot's token."""
        head = json.loads(self.opening().text)
        slot, stamp = int(head['head']) + 1, int(head['stamp'])
        instant = lambda milliseconds: '%010d.%03d' % (milliseconds // 1000, milliseconds % 1000)
        row = lambda kind, key, text: json.dumps({'seq': slot, 'kind': kind, 'key': key, 'deleted': 0, 'body': text, 's1': '', 's2': '', 'n1': 0, 'n2': 0,
            't1': '0000000000.000000', 'a1': [], 'a2': [], 'commit_id': str(uuid.uuid4()), 'prev': slot - 1, 'void': 0, 'writer': self.session,
            'issued_at': instant(stamp), 'valid_until': instant(9999999999999)})
        block = (row('commit', '%020d' % slot, '') + '\n' + row('probe', 'row', body) + '\n').encode()
        return self.send('INSERT INTO control FORMAT JSONEachRow', [('insert_deduplication_token', f'slot-{slot}')] + COMMIT, body=block)

    def bodies(self):
        answer = self.send("SELECT body FROM control WHERE kind = 'probe' ORDER BY seq FORMAT JSONEachRow")
        return [json.loads(line)['body'] for line in answer.text.splitlines()] if answer.done else answer


def listeners(pid):
    """The TCP sockets a process listens on, from /proc: (address, port) of each."""
    inodes = set()
    for descriptor in Path(f'/proc/{pid}/fd').iterdir():
        try:
            target = os.readlink(descriptor)
        except OSError:
            continue
        if target.startswith('socket:['):
            inodes.add(target[8:-1])
    found = []
    for table, width in (('tcp', 8), ('tcp6', 32)):
        for line in Path(f'/proc/{pid}/net/{table}').read_text().splitlines()[1:]:
            fields = line.split()
            if fields[3] == '0A' and fields[9] in inodes:
                address, port = fields[1].rsplit(':', 1)
                found.append((address, int(port, 16)))
    return found


def refused_init(root, reason, prepare, manifest=None):
    """`init` on a state root prepared by `prepare` exits 1 with the fixed reason and writes nothing into the root."""
    lane = lanes.Lane(root, manifest or MANIFEST, os.environ['CH_PROVIDER'], state=reason.split()[0] + '-' + secrets.token_hex(3))
    prepare(lane.state)
    before = sorted(str(path) for path in lane.state.rglob('*')) if lane.state.exists() and not lane.state.is_symlink() else None
    status, output = lane.provider('init')
    after = sorted(str(path) for path in lane.state.rglob('*')) if lane.state.exists() and not lane.state.is_symlink() else None
    return status == 1 and f'shared ClickHouse provider failed: {reason};' in output and before == after, f'{status} {output!r}'


# `init` in a process that kills itself right after its Nth step on the file system (a directory made, a file opened,
# synced, linked or unlinked): what such a death leaves is on the disk as a real one leaves it, no cleanup having run.
INTERRUPTED = r'''
import importlib.util, io, json, os, signal, sys
spec = importlib.util.spec_from_file_location('provider', sys.argv[1])
provider = importlib.util.module_from_spec(spec)
spec.loader.exec_module(provider)
limit, done = int(sys.argv[3]), 0
def counted(function):
    def call(*arguments, **named):
        global done
        result = function(*arguments, **named)
        done += 1
        if done == limit:
            os.kill(os.getpid(), signal.SIGKILL)
        return result
    return call
for module, name in ((os, 'mkdir'), (os, 'open'), (os, 'fdopen'), (os, 'fsync'), (os, 'link'), (os, 'unlink'), (io, 'open')):
    setattr(module, name, counted(getattr(module, name)))
provider.initialize(json.loads(sys.argv[2]))
'''


def interrupted_inits(root):
    """`init` of a new state root, killed after each of its steps in turn: for each, the names it left in the root,
    whether a marker it left is whole, and whether the provider's `init` then completes the root."""
    text, left = 'clickhouse-26.10\n', []
    for limit in range(1, 100):
        state = root / f'interrupted-{limit}'
        cfg = dict(MANIFEST, stateDirectory=str(state))
        died = subprocess.run([sys.executable, '-c', INTERRUPTED, os.environ['CH_PROVIDER'], json.dumps(cfg), str(limit)], capture_output=True, timeout=60)
        if died.returncode == 0:
            return left
        if died.returncode != -signal.SIGKILL:
            raise AssertionError(f'init ended otherwise than by its own kill at step {limit}: {died}')
        names = sorted(path.name for path in state.iterdir()) if state.exists() else []
        marker = state / 'ponygirls-provider-v1'
        whole = not marker.exists() or marker.read_text() == text
        manifest = root / f'interrupted-{limit}.json'
        manifest.write_text(json.dumps(cfg))
        again = subprocess.run([sys.executable, os.environ['CH_PROVIDER'], 'init', str(manifest)], capture_output=True, text=True, timeout=60)
        completed = (again.returncode == 0 and marker.read_text() == text and (state / 'data').is_dir()
            and len((state / 'admin-password').read_text().strip()) == 64 and state.stat().st_mode & 0o777 == 0o700)
        left.append({'step': limit, 'names': names, 'whole': whole, 'completed': completed, 'said': again.stderr.strip()})
    raise AssertionError('init did not end within a hundred steps')


class Recorder(http.server.BaseHTTPRequestHandler):
    """A listener that is not the server: it answers nothing with success and keeps what it was sent."""
    seen = []

    def answer(self):
        Recorder.seen.append((self.command, self.path, sorted(name.lower() for name in self.headers.keys())))
        self.send_response(503)
        self.end_headers()
    do_GET = do_POST = answer

    def log_message(self, *arguments):
        pass


def main():
    root = Path(tempfile.mkdtemp(prefix='ponygirls-ch-rehearsal-'))
    lane = lanes.Lane(root, MANIFEST, os.environ['CH_PROVIDER'])
    keys = sorted(lane.config['databases'])
    names = {key: lane.config['databases'][key]['name'] for key in keys}
    users = {key: lane.config['databases'][key]['user'] for key in keys}
    outputs = []

    def run(*arguments, **named):
        status, output = lane.provider(*arguments, **named)
        outputs.append(output)
        return status, output

    try:
        # The state root: marked when new, refused when unmarked or foreign, before any server runs on it.
        status, output = run('init')
        marker = lane.state / 'ponygirls-provider-v1'
        secret = lane.state / 'admin-password'
        check('init-marks-a-new-state-root', status == 0 and marker.read_text() == 'clickhouse-26.10\n' and (lane.state / 'data').is_dir()
            and lane.state.stat().st_mode & 0o777 == 0o700 and secret.stat().st_mode & 0o777 == 0o600, output)
        kept = secret.read_bytes()
        check('init-again-changes-nothing', run('init')[0] == 0 and secret.read_bytes() == kept and marker.read_text() == 'clickhouse-26.10\n')
        # A start that dies anywhere in init: the marker is there whole or not at all, and the next start goes on.
        left = interrupted_inits(root)
        check('init-killed-at-any-step-leaves-no-partial-marker', all(entry['whole'] for entry in left), [entry for entry in left if not entry['whole']])
        check('init-after-one-killed-at-any-step-completes-the-root', all(entry['completed'] for entry in left), [entry for entry in left if not entry['completed']])
        temporary = lambda entry, name: any(found.startswith('.' + name + '.') for found in entry['names'])
        shapes = {
            'before-the-marker-with-its-temporary': lambda e: 'ponygirls-provider-v1' not in e['names'] and temporary(e, 'ponygirls-provider-v1'),
            'marked-with-the-temporary-still-there': lambda e: 'ponygirls-provider-v1' in e['names'] and temporary(e, 'ponygirls-provider-v1'),
            'marked-without-data': lambda e: 'ponygirls-provider-v1' in e['names'] and 'data' not in e['names'],
            'data-without-the-administrator-secret': lambda e: 'data' in e['names'] and 'admin-password' not in e['names'],
            'secret-with-its-temporary-still-there': lambda e: 'admin-password' in e['names'] and temporary(e, 'admin-password'),
        }
        check('init-was-killed-at-every-point-of-its-sequence', all(any(shape(entry) for entry in left) for shape in shapes.values()),
            ([name for name, shape in shapes.items() if not any(shape(entry) for entry in left)], [(entry['step'], entry['names']) for entry in left]))
        check('unmarked-state-root-refused', *refused_init(root, 'refusing adoption of an unmarked state root', lambda state: (state / 'data').mkdir(parents=True, mode=0o700) or state.chmod(0o700)))
        def foreign(text):
            def prepare(state):
                state.mkdir(mode=0o700)
                (state / 'ponygirls-provider-v1').write_text(text)
                (state / 'data').mkdir()
            return prepare
        check('state-root-of-the-postgresql-provider-refused', *refused_init(root, 'unknown state root ownership marker', foreign('postgresql-18\n')))
        check('state-root-of-another-version-line-refused', *refused_init(root, 'unknown state root ownership marker', foreign('clickhouse-25.8\n')))
        check('state-root-open-to-others-refused', *refused_init(root, 'state root must be private and not a symlink', lambda state: state.mkdir(mode=0o750)))
        def linked(state):
            (root / (state.name + '-target')).mkdir(mode=0o700)
            state.symlink_to(root / (state.name + '-target'))
        check('state-root-behind-a-symlink-refused', *refused_init(root, 'state root must be private and not a symlink', linked))
        check('another-version-line-of-the-server-refused', *refused_init(root, 'server version line is not the one this provider was checked with',
            lambda state: None, dict(MANIFEST, versionLine='27.1')))
        refusing = lanes.Lane(root, MANIFEST, os.environ['CH_PROVIDER'], state='unmarked-serve')
        (refusing.state / 'data').mkdir(parents=True, mode=0o700)
        refusing.state.chmod(0o700)
        status, output = refusing.provider('serve', timeout=30)
        check('no-server-starts-on-a-refused-state-root', status == 1 and 'refusing adoption of an unmarked state root' in output and not refusing.pings()
            and sorted(path.name for path in refusing.state.iterdir()) == ['data'], output)

        # While no server answers, provisioning waits within its bound and sends no credential to whoever listens.
        check('production-readiness-bound-is-a-minute', provider.READY_SECONDS == 60)
        fake = http.server.ThreadingHTTPServer(('127.0.0.1', lane.port), Recorder)
        threading.Thread(target=fake.serve_forever, daemon=True).start()
        try:
            waiting = dict(lane.config, databases={'haystack': dict(lane.config['databases']['haystack'])})
            provider.READY_SECONDS = 3
            started = time.monotonic()
            try:
                provider.provision(waiting, 'haystack', False)
                reason = None
            except provider.ProviderError as failure:
                reason = str(failure)
            waited = time.monotonic() - started
        finally:
            provider.READY_SECONDS = 60
            fake.shutdown()
            fake.server_close()
        check('provisioning-waits-for-the-server-within-its-bound-and-not-beyond', reason == 'database readiness deadline exceeded' and 3 <= waited < 10, f'{reason} after {waited}')
        check('no-credential-is-sent-while-the-server-is-awaited', Recorder.seen and all(method == 'GET' and path == '/ping' and
            'x-clickhouse-key' not in sent and 'authorization' not in sent for method, path, sent in Recorder.seen), Recorder.seen)

        # The server, from the written configuration alone.
        lane.start()
        check('server-starts-from-the-written-configuration', lane.running())
        check('one-listener-on-ipv4-loopback', listeners(lane.process.pid) == [('0100007F', lane.port)], listeners(lane.process.pid))
        admin_user, admin_secret = lane.admin()
        refusals = {
            'no-user-named': lane.ask(None, None, 'SELECT 1'),
            'default-without-a-password': lane.ask('default', None, 'SELECT 1'),
            'default-with-an-empty-password': lane.ask('default', '', 'SELECT 1'),
            'default-with-a-password': lane.ask('default', 'default', 'SELECT 1'),
            'default-in-the-address': lane.ask(None, None, 'SELECT 1', settings=[('user', 'default'), ('password', '')]),
            'administrator-without-a-password': lane.ask(admin_user, None, 'SELECT 1'),
            'administrator-with-a-wrong-password': lane.ask(admin_user, admin_secret[:-1], 'SELECT 1'),
        }
        check('request-without-a-secret-refused', all(answer.refused(194, 516) for answer in refusals.values()), refusals)
        pages = {path: lane.opener.open(lane.url + path, timeout=10).read() for path in ('/ping', '/replicas_status', '/play', '/dashboard')}
        asked_by_address = lane.ask(None, None, '', settings=[('query', 'SELECT 1')])
        check('without-credentials-only-the-liveness-word-and-static-pages-are-answered', pages['/ping'] == b'Ok.\n' and pages['/replicas_status'] == b'Ok.\n'
            and all(pages[path].lstrip().lower().startswith((b'<!doctype html', b'<html')) for path in ('/play', '/dashboard')) and asked_by_address.refused(194), asked_by_address)
        check('administrator-answers-with-the-state-root-secret', lane.as_admin('SELECT currentUser()') == admin_user)
        passwordless = [lane.ask(admin_user, admin_secret, statement) for statement in ('CREATE USER nobody', 'CREATE USER nobody NOT IDENTIFIED',
            'CREATE USER nobody IDENTIFIED WITH no_password', "CREATE USER nobody IDENTIFIED WITH plaintext_password BY 'visible'")]
        check('no-account-without-a-hashed-secret-can-be-made', all(answer.refused(36) for answer in passwordless)
            and lane.as_admin('SELECT groupArray(name) FROM system.users') == f"['{admin_user}']", passwordless)
        check('nothing-in-profiles-quotas-row-policies', lane.as_admin("SELECT (SELECT groupArray(name) FROM system.settings_profiles), "
            "(SELECT count() FROM system.settings_profile_elements WHERE profile_name IS NOT NULL OR setting_name IS NOT NULL), "
            "(SELECT count() FROM system.quotas), (SELECT count() FROM system.row_policies), (SELECT count() FROM system.roles)") == "['default']\t0\t0\t0\t0")
        check('no-table-keeps-statements', lane.as_admin("SELECT count() FROM system.tables WHERE database = 'system' AND name IN "
            "('query_log', 'query_thread_log', 'query_views_log', 'text_log', 'trace_log', 'part_log', 'session_log', 'processors_profile_log', 'asynchronous_insert_log', 'crash_log')") == '0')
        check('no-cluster-and-no-keeper', lane.as_admin('SELECT count() FROM system.clusters') == '0' and lane.ask(admin_user, admin_secret,
            "CREATE TABLE default.replicated(a Int32) ENGINE = ReplicatedMergeTree('/x', 'r') ORDER BY a").status != 200)
        backups = [lane.ask(admin_user, admin_secret, f"BACKUP DATABASE default TO {place}") for place in ("File('backup')", "Disk('default', 'backup')")]
        check('administrator-has-no-place-for-a-backup', all(answer.refused(318) for answer in backups), backups)
        check('server-clock-is-utc', lane.as_admin('SELECT serverTimezone()') == 'UTC')

        # Provisioning: a database and a restricted user per key, by the provider's script.
        for key in keys:
            status, output = run('provision', key)
            file = Path(lane.config['databases'][key]['passwordFile'])
            check(f'{key}-provisioned-with-a-created-password', status == 0 and file.stat().st_mode & 0o777 == 0o600
                and len(file.read_text().strip()) == 64 and file.read_text().strip().isascii(), output)
            check(f'{key}-signs-in-with-its-file', lane.as_key(key, 'SELECT currentUser(), currentDatabase()').text.strip() == f'{users[key]}\t{names[key]}')
            wrong = [lane.ask(users[key], None, 'SELECT 1'), lane.ask(users[key], '', 'SELECT 1'), lane.ask(users[key], lane.password(key)[:-1], 'SELECT 1')]
            check(f'{key}-refused-without-its-secret', all(answer.refused(194, 516) for answer in wrong), wrong)
            check(f'{key}-has-exactly-the-provider-privileges', sorted(lane.as_admin(f'SHOW GRANTS FOR {users[key]}').splitlines()) == provider.shown_grants(names[key], users[key]))
        units = {key: Units(lane, key) for key in keys}
        for key in keys:
            unit = units[key]
            created = unit.tables()
            check(f'{key}-creates-the-engine-tables', all(answer.done for answer in created), created)
            registered, committed = unit.register(), unit.commit('row of ' + key)
            check(f'{key}-commits-and-reads-under-the-pinned-settings', registered.done and committed.done and unit.bodies() == ['row of ' + key], (registered, committed))
            check(f'{key}-is-under-no-setting-and-no-constraint', lane.ask(users[key], lane.password(key),
                'SELECT countIf(changed), countIf(readonly OR min IS NOT NULL OR max IS NOT NULL) FROM system.settings').text.strip() == '0\t0')
            check(f'{key}-sees-its-own-database-only', lane.as_key(key, 'SELECT groupArray(name) FROM system.databases').text.strip() == f"['{names[key]}']"
                and lane.as_key(key, 'SELECT groupUniqArray(database) FROM system.tables').text.strip() == f"['{names[key]}']")
        for key in keys:
            for other in keys:
                if other == key:
                    continue
                foreign_statements = {
                    'read': f'SELECT count() FROM {names[other]}.control',
                    'write': f"INSERT INTO {names[other]}.incarnation VALUES ('x', 1)",
                    'create': f'CREATE TABLE {names[other]}.intruder(a Int32) ENGINE = MergeTree ORDER BY a',
                    'join-get': f"SELECT joinGet('{names[other]}.incarnation', 'ok', 'x')",
                }
                answers = {name: lane.as_key(key, statement) for name, statement in foreign_statements.items()}
                inside = lane.ask(users[key], lane.password(key), 'SELECT count() FROM control', names[other])
                check(f'{key}-cannot-read-or-write-{other}', all(answer.refused(ACCESS_DENIED) for answer in answers.values()) and inside.refused(ACCESS_DENIED), (answers, inside))
            check(f'{key}-rows-untouched-by-the-others', units[key].bodies() == ['row of ' + key])
        subject = keys[0]
        forbidden = ['DROP TABLE control', 'TRUNCATE TABLE control', 'ALTER TABLE control ADD COLUMN extra Int32', 'ALTER TABLE control DELETE WHERE 1',
            'DELETE FROM control WHERE 1', 'OPTIMIZE TABLE control', 'RENAME TABLE control TO moved', 'CREATE DATABASE intruder', 'DROP DATABASE ' + names[subject],
            "CREATE USER intruder IDENTIFIED WITH sha256_password BY 'Visible-0123456789'", f'GRANT SELECT ON {names[keys[1]]}.* TO {users[subject]}',
            f'GRANT SELECT ON {names[subject]}.* TO {users[keys[1]]}', f'ALTER USER {users[subject]} HOST ANY', f'ALTER USER {users[subject]} SETTINGS max_threads = 1',
            'CREATE ROLE intruder', 'CREATE QUOTA intruder', f'CREATE ROW POLICY intruder ON {names[subject]}.control USING 1 TO ALL',
            'CREATE SETTINGS PROFILE intruder', 'CREATE FUNCTION intruder AS x -> x', 'CREATE DICTIONARY intruder(a UInt64) PRIMARY KEY a SOURCE(NULL()) LAYOUT(FLAT()) LIFETIME(0)',
            'CREATE TABLE memory(a Int32) ENGINE = Memory', 'CREATE TABLE log(a Int32) ENGINE = Log', "CREATE TABLE remote(a String) ENGINE = URL('http://127.0.0.1:1/', 'LineAsString')",
            "CREATE TABLE file(a String) ENGINE = File('LineAsString')", 'CREATE TEMPORARY TABLE temporary(a Int32)',
            "SELECT * FROM url('http://127.0.0.1:1/', 'LineAsString')", "SELECT * FROM remote('127.0.0.1', system.one)", "SELECT * FROM file('x', 'LineAsString')",
'SELECT count() FROM system.users', 'SELECT count() FROM system.grants', 'SELECT count() FROM system.processes',
            'SELECT count() FROM system.parts', 'SELECT count() FROM system.server_settings', 'SELECT count() FROM information_schema.tables',
            'SYSTEM SHUTDOWN', 'SYSTEM FLUSH LOGS', 'SYSTEM RELOAD CONFIG', "BACKUP TABLE control TO File('x')", 'KILL QUERY WHERE 1']
        denied = {statement: lane.as_key(subject, statement) for statement in forbidden}
        check('a-key-can-do-nothing-beyond-its-privileges', all(answer.refused(ACCESS_DENIED) for answer in denied.values()),
            {statement: answer for statement, answer in denied.items() if not answer.refused(ACCESS_DENIED)})

        # What the privileges allow beyond the engine's statements, so that the README's list of it stays true.
        beyond = [lane.as_key(subject, statement, settings=settings) for statement, settings in [
            ('CREATE VIEW seen AS SELECT key, body FROM control', []), ('SELECT count() FROM seen', []), ('SELECT count() FROM numbers(3)', [('max_threads', '64')]),
            ("SELECT * FROM format(JSONEachRow, '{\"a\":1}')", [])]]
        check('a-key-can-also-make-a-view-of-its-own-tables-and-send-its-own-settings', all(answer.done for answer in beyond), beyond)

        # Each privilege is needed: without it a statement of the engine is refused for want of it, and provisioning
        # again gives it back.
        database, user = names[subject], users[subject]
        unit = units[subject]
        needs = [
            ('CREATE-TABLE', [f'REVOKE CREATE TABLE ON {database}.* FROM {user}'], lambda: unit.send(INCARNATION), f'CREATE TABLE ON {database}.incarnation'),
            ('INSERT', [f'REVOKE INSERT ON {database}.* FROM {user}'], unit.register, f'INSERT(session, ok) ON {database}.incarnation'),
            ('SELECT-for-the-opening-read', [f'REVOKE SELECT ON {database}.* FROM {user}'], unit.opening, f'SELECT(seq, kind, key) ON {database}.control'),
            # Reading `control` alone does not make a commit: its block is checked against `incarnation` (the constraint `registered`).
            ('SELECT-for-the-commit', [f'REVOKE SELECT ON {database}.* FROM {user}', f'GRANT SELECT ON {database}.control TO {user}'],
                lambda: unit.commit('never lands'), f'SELECT(session, ok) ON {database}.incarnation'),
            ('TABLE-ENGINE-Join', [f'REVOKE TABLE ENGINE ON Join FROM {user}'], lambda: unit.send(INCARNATION.replace('incarnation', 'second_incarnation')), 'TABLE ENGINE ON Join'),
            ('TABLE-ENGINE-MergeTree', [f'REVOKE TABLE ENGINE ON MergeTree FROM {user}'], lambda: unit.send(control(database).replace('control(', 'second_control(')), 'TABLE ENGINE ON MergeTree'),
        ]
        for label, withholding, statement, named in needs:
            for change in withholding:
                lane.as_admin(change)
            answer = statement()
            status, output = run('provision', subject)
            check(f'privilege-needed-{label}', answer.refused(ACCESS_DENIED) and f'necessary to have the grant {named}' in answer.text and status == 0
                and sorted(lane.as_admin(f'SHOW GRANTS FOR {user}').splitlines()) == provider.shown_grants(database, user), (answer, output))
        check('engine-statements-pass-again-after-provisioning', all(answer.done for answer in unit.tables()) and unit.register().done
            and unit.commit('second row').done and unit.bodies() == ['row of ' + subject, 'second row'])

        # Provisioning again: nothing is rotated, what does not belong is removed or refused.
        files = {key: Path(lane.config['databases'][key]['passwordFile']).read_bytes() for key in keys}
        def stored():
            """What the state root keeps of each user's password: the name, and its salted hash."""
            found = {}
            for path in (lane.state / 'data' / 'access').glob('*.sql'):
                match = re.match(r"ATTACH USER (\w+) IDENTIFIED WITH sha256_hash BY '([0-9A-F]{64})' SALT '([0-9a-f]{64})' HOST LOCAL;", path.read_text())
                if match:
                    found[match.group(1)] = match.group(2, 3)
            return found
        before = stored()
        check('every-key-has-a-stored-salted-hash-and-no-password', sorted(before) == sorted(users.values())
            and all(digest == hashlib.sha256((lane.password(key) + before[users[key]][1]).encode()).hexdigest().upper() for key in keys for digest in [before[users[key]][0]]), before.keys())
        for key in keys:
            status, output = run('provision', key)
            check(f'{key}-provisioned-again-keeps-file-and-hash', status == 0 and Path(lane.config['databases'][key]['passwordFile']).read_bytes() == files[key], output)
        check('stored-users-unchanged-by-provisioning-again', stored() == before)
        lane.as_admin(f'GRANT SELECT, INSERT, ALTER, DROP TABLE, CREATE DATABASE ON *.*, TABLE ENGINE ON Memory TO {user}')
        status, output = run('provision', subject)
        check('privileges-beyond-the-provider-are-removed', status == 0 and sorted(lane.as_admin(f'SHOW GRANTS FOR {user}').splitlines()) == provider.shown_grants(database, user), output)
        lane.as_admin(f'ALTER USER {user} HOST ANY')
        status, output = run('provision', subject)
        check('user-is-bound-to-this-host-again', status == 0 and lane.as_admin(f"SELECT host_names, host_ip, host_names_like FROM system.users WHERE name = '{user}'") == "['localhost']\t[]\t[]", output)
        # The last field: whether the user's own view of its settings shows the change (a setting or a constraint
        # that reached it), which the provider asks as the user beside what it reads as the administrator.
        nonconforming = [
            ('a-quota', f'CREATE QUOTA probe FOR INTERVAL 1 hour MAX queries = 1000000 TO {user}', 'DROP QUOTA probe', False),
            ('a-quota-for-all', 'CREATE QUOTA probe FOR INTERVAL 1 hour MAX queries = 1000000 TO ALL', 'DROP QUOTA probe', False),
            ('a-row-policy', f'CREATE ROW POLICY probe ON {database}.control USING 1 TO ALL', f'DROP ROW POLICY probe ON {database}.control', False),
            ('a-setting-of-the-user', f'ALTER USER {user} SETTINGS max_threads = 1', f'ALTER USER {user} SETTINGS NONE', True),
            ('a-constraint-of-the-user', f'ALTER USER {user} SETTINGS max_execution_time = 20 READONLY', f'ALTER USER {user} SETTINGS NONE', True),
            ('a-role', f'CREATE ROLE probe; GRANT probe TO {user}', 'DROP ROLE probe', False),
            # Bound from the profile's side: nothing of these is recorded with the user.
            ('a-settings-profile-bound-to-the-user', f'CREATE SETTINGS PROFILE probe SETTINGS max_threads = 1 TO {user}', 'DROP SETTINGS PROFILE probe', True),
            ('a-settings-profile-bound-to-all', 'CREATE SETTINGS PROFILE probe SETTINGS max_threads = 1 TO ALL', 'DROP SETTINGS PROFILE probe', True),
            ('a-constraint-of-a-profile-bound-to-all', 'CREATE SETTINGS PROFILE probe SETTINGS max_execution_time = 20 READONLY TO ALL', 'DROP SETTINGS PROFILE probe', True),
            ('a-filter-of-a-profile-bound-to-the-user', f"CREATE SETTINGS PROFILE probe SETTINGS filter = '1' TO {user}", 'DROP SETTINGS PROFILE probe', True),
        ]
        seen = {}
        for name, change, undo, reaches_settings in nonconforming:
            for statement in change.split('; '):
                lane.as_admin(statement)
            status, output = run('provision', subject)
            # The provider's own question to the user's settings, alone: it must not depend on the administrator's view.
            seen[name] = provider.plain_settings(provider.Server(lane.config), user, lane.password(subject)) if hasattr(provider, 'plain_settings') else None
            lane.as_admin(undo)
            check(f'provisioning-refuses-{name}', status == 1 and 'provisioned database or user is not as this provider leaves them' in output, output)
        check('the-user-itself-sees-every-setting-and-constraint-that-reached-it', seen == {name: not reaches for name, _, _, reaches in nonconforming}, seen)
        # Bound to all but the key's user, or to the administrator alone, nothing is bound to the key: it conforms.
        for name, change, undo in [
                ('a-settings-profile-for-all-but-the-user', f'CREATE SETTINGS PROFILE probe SETTINGS max_threads = 1 TO ALL EXCEPT {user}', 'DROP SETTINGS PROFILE probe'),
                ('a-quota-for-all-but-the-user', f'CREATE QUOTA probe FOR INTERVAL 1 hour MAX queries = 1000000 TO ALL EXCEPT {user}', 'DROP QUOTA probe'),
                ('a-settings-profile-of-the-administrator', f'CREATE SETTINGS PROFILE probe SETTINGS max_threads = 1 TO {admin_user}', 'DROP SETTINGS PROFILE probe')]:
            lane.as_admin(change)
            status, output = run('provision', subject)
            other = lane.provider('provision', keys[1])[0]
            lane.as_admin(undo)
            check(f'provisioning-passes-with-{name}', status == 0 and other == (0 if name.endswith('administrator') else 1), (status, other, output))
        check('provisioning-passes-once-they-are-gone', run('provision', subject)[0] == 0 and provider.plain_settings(provider.Server(lane.config), user, lane.password(subject)))

        # A password that does not match is a failure, never a rotation.
        file = Path(lane.config['databases'][subject]['passwordFile'])
        replacement = secrets.token_urlsafe(48)
        file.write_text(replacement + '\n')
        status, output = run('provision', subject)
        check('replaced-password-file-fails-without-rotation', status == 1 and 'runtime authentication failed; existing user password was NOT rotated' in output
            and replacement not in output and stored() == before, output)
        check('replaced-password-does-not-sign-in', lane.ask(user, replacement, 'SELECT 1').refused(516))
        file.write_bytes(files[subject])
        check('original-password-still-signs-in', run('provision', subject)[0] == 0 and lane.as_key(subject, 'SELECT 1').done)
        for name, content in [('a-space', b'two words\n'), ('a-second-line', b'first\nsecond\n'), ('no-character', b'\n'), ('a-letter-outside-ascii', 'p\u00e4ss\n'.encode()),
                ('a-tab', b'a\tb\n'), ('too-many-bytes', b'x' * 4097)]:
            lane.config['databases']['probe'] = {'name': 'probe', 'user': 'probe', 'passwordFile': str(root / 'secrets' / 'probe'), 'createPassword': False}
            lane.write()
            (root / 'secrets' / 'probe').write_bytes(content)
            (root / 'secrets' / 'probe').chmod(0o600)
            status, output = run('provision', 'probe')
            check(f'password-of-{name}-refused-before-anything-is-made', status == 1 and 'credential must be nonempty bounded single-line visible ASCII' in output
                and lane.as_admin("SELECT (SELECT count() FROM system.users WHERE name = 'probe'), (SELECT count() FROM system.databases WHERE name = 'probe')") == '0\t0', output)
        (root / 'secrets' / 'probe').unlink()
        status, output = run('provision', 'probe')
        check('missing-password-without-permission-to-create-fails', status == 1 and not (root / 'secrets' / 'probe').exists(), output)
        given = '!' + secrets.token_urlsafe(24) + '~'
        (root / 'secrets' / 'probe').write_text(given + '\n')
        (root / 'secrets' / 'probe').chmod(0o600)
        status, output = run('provision', 'probe')
        check('given-password-is-used-as-it-is', status == 0 and lane.ask('probe', given, 'SELECT currentUser()', 'probe').text.strip() == 'probe', output)
        (root / 'secrets' / 'probe').chmod(0o640)
        check('password-file-open-to-a-group-refused', run('provision', 'probe')[0] == 1)
        for label, reserved in [('the-default-database', {'name': 'default', 'user': 'probe2'}), ('the-system-database', {'name': 'system', 'user': 'probe2'}),
                ('the-default-user', {'name': 'probe2', 'user': 'default'}), ('the-administrator', {'name': 'probe2', 'user': admin_user}),
                ('a-capital-letter', {'name': 'Probe2', 'user': 'probe2'}), ('a-statement-in-a-name', {'name': 'probe2`; DROP DATABASE haystack; --', 'user': 'probe2'})]:
            lane.config['databases']['probe2'] = dict(reserved, passwordFile=str(root / 'secrets' / 'probe2'), createPassword=True)
            lane.write()
            status, output = run('provision', 'probe2')
            check(f'key-naming-{label}-refused-before-anything-is-made', status == 1 and 'database and user names must be plain unreserved identifiers' in output
                and not (root / 'secrets' / 'probe2').exists(), output)
        del lane.config['databases']['probe2']
        lane.write()

        # What a failed statement leaves in the server's log: nothing of its text or of the values its error quotes.
        canaries = {name: f'canary-{name}-{secrets.token_hex(8)}' for name in ('inline', 'parameter', 'thrown', 'syntax', 'constraint', 'cut')}
        # The error of a row that cannot be read quotes its first ten characters.
        canaries['row'] = 'r' + secrets.token_hex(5)[:9]
        made = unit.send(f"CREATE TABLE IF NOT EXISTS checked(a String, CONSTRAINT keeps CHECK a != '{canaries['constraint']}') ENGINE = MergeTree ORDER BY a")
        failing = [
            unit.send(f"SELECT CAST('{canaries['inline']}', 'UInt64')"),
            unit.send('SELECT {x:UInt64}', [('param_x', canaries['parameter'])]),
            unit.send('INSERT INTO checked FORMAT JSONEachRow', body=('{"a": ' + canaries['row'] + '}\n').encode()),
            unit.send(f"SELECT throwIf(1, '{canaries['thrown']}')"),
            unit.send(f'SELEC {canaries["syntax"]}'),
            unit.send('INSERT INTO checked FORMAT JSONEachRow', body=(json.dumps({'a': canaries['constraint']}) + '\n').encode()),
            lane.as_key(subject, 'INSERT INTO checked FORMAT JSONEachRow', settings=[('async_insert', '1'), ('wait_for_async_insert', '1')], body=('{"a": ' + canaries['row'] + '}\n').encode()),
        ]
        # A body cut short of its declared length, as a client that died sends it.
        cut = b'{"a": "' + canaries['cut'].encode() + b'x' * 64
        query = urllib.parse.urlencode([('query', 'INSERT INTO checked FORMAT JSONEachRow'), ('database', database)] + PINNED)
        with socket.create_connection(('127.0.0.1', lane.port), timeout=30) as raw:
            raw.sendall((f'POST /?{query} HTTP/1.1\r\nHost: localhost\r\nX-ClickHouse-User: {user}\r\nX-ClickHouse-Key: {lane.password(subject)}\r\n'
                f'Content-Length: {len(cut) + 100}\r\n\r\n').encode() + cut)
            raw.shutdown(socket.SHUT_WR)
            cut_answer = raw.recv(64)
        check('statements-with-canaries-failed', made.done and all(not answer.done for answer in failing) and not cut_answer.startswith(b'HTTP/1.1 200')
            and all(any(canary in answer.text for answer in failing) for name, canary in canaries.items() if name != 'cut'), (made, failing, cut_answer))
        time.sleep(1)
        log = lane.log.read_text(errors='replace')
        check('failed-statements-leave-neither-text-nor-values-in-the-server-log', not [name for name, canary in canaries.items() if canary in log], log[-3000:])

        # Stop, start, kill: what was acknowledged is there, and so is every user.
        check('server-stops-cleanly-on-sigterm', lane.stop() == 0)
        lane.start()
        check('restart-keeps-databases-users-and-rows', all(units[key].bodies()[0] == 'row of ' + key for key in keys) and before.items() <= stored().items())
        check('provisioning-after-a-restart-changes-nothing', all(run('provision', key)[0] == 0 for key in keys))
        # A writer registers with one incarnation of the server: after a restart its block is refused until it registers again.
        stale = unit.commit('from before the restart')
        check('a-writer-of-the-previous-incarnation-is-refused', stale.refused(469) and 'registered' in stale.text, stale)
        unit.session = str(uuid.uuid4())
        check('a-registered-writer-commits', unit.register().done and unit.commit('third row').done)
        lane.kill()
        lane.start()
        check('killed-server-starts-again-with-every-acknowledged-row', unit.bodies() == ['row of ' + subject, 'second row', 'third row'] and
            all(lane.as_key(key, 'SELECT 1').done for key in keys))

        # No secret in what the provider printed, in the server's log, or in the state root beside its own file.
        hidden = {key: lane.password(key) for key in keys} | {'administrator': admin_secret, 'given': given, 'replacement': replacement}
        log = lane.log.read_text(errors='replace')
        check('no-secret-in-the-output-of-the-provider', not [name for name, value in hidden.items() if any(value in output for output in outputs)])
        check('no-secret-in-the-server-log', not [name for name, value in hidden.items() if value in log])
        lane.stop()
        holding = [str(path.relative_to(lane.state)) for path in lane.state.rglob('*') if path.is_file() and not path.is_symlink()
            and any(value.encode() in path.read_bytes() for value in hidden.values())]
        check('no-secret-in-the-state-root-but-the-administrator-file', holding == ['admin-password'], holding)
        check('state-root-and-its-files-are-private', all(path.stat().st_mode & 0o077 == 0 for path in [lane.state, *lane.state.rglob('*')] if not path.is_symlink()))

        # A copy of the stopped state root is the whole store: at another path and port it serves the same.
        moved = lanes.Lane(root, MANIFEST, os.environ['CH_PROVIDER'], state='moved')
        shutil.copytree(lane.state, moved.state, symlinks=True)
        moved.start()
        try:
            there = {key: Units(moved, key) for key in keys}
            check('copied-state-root-serves-at-its-new-path', there[subject].bodies() == ['row of ' + subject, 'second row', 'third row']
                and all(moved.as_key(key, 'SELECT currentUser()').text.strip() == users[key] for key in keys) and all(moved.provider('provision', key)[0] == 0 for key in keys))
        finally:
            moved.kill()

        # A lost marker is not repaired: the data is then unmarked.
        marker.unlink()
        status, output = run('init')
        check('lost-marker-refuses-the-data', status == 1 and 'refusing adoption of an unmarked state root' in output and not marker.exists(), output)
        # The administrator's secret is in the configuration only by its hash and in nothing stored: a lost file is a new secret.
        marker.write_text('clickhouse-26.10\n')
        secret.unlink()
        lane.start()
        check('lost-administrator-secret-is-made-anew-and-keys-stay', secret.read_bytes() != kept and all(lane.as_key(key, 'SELECT 1').done for key in keys)
            and run('provision', subject)[0] == 0 and Path(lane.config['databases'][subject]['passwordFile']).read_bytes() == files[subject])
    finally:
        lane.kill()
        shutil.rmtree(root, ignore_errors=True)
    print(f'{len(passed)} cases hold', flush=True)


if __name__ == '__main__':
    main()
