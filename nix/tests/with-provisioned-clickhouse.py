#!/usr/bin/env python3
"""Run a bounded test command against ONLY a new disposable ClickHouse server that the provider itself made
(nix/clickhouse): the server runs on the provider's written configuration, started by the provider's script, and every
key of the manifest is a database with a restricted user that the provider's script provisioned. No connection argument
is accepted: the command can never be pointed at a live server.

Usage: with-provisioned-clickhouse.py [--child-timeout-seconds=N] [--key=KEY] [--withhold=PRIVILEGE] COMMAND [ARG...]
  PONYGIRLS_CLICKHOUSE_MANIFEST  the provider's manifest as policy.nix writes it (the pinned shells and the checks set it
                                 to the fixture's: nix/tests/provisioned-clickhouse-fixture.nix)
  PONYGIRLS_CLICKHOUSE_PROVIDER  the provider's script; default nix/clickhouse/provider.py beside this file's tree
  --key=KEY                      the key the command works in; default: the manifest's first in name order
  --withhold=PRIVILEGE           development only: after provisioning, the administrator revokes PRIVILEGE (one of the
                                 provider's: SELECT, INSERT, CREATE TABLE, or TABLE ENGINE ON <engine>) from that key's
                                 user, to see which statement of the command needs it

Of the manifest only what names a place is replaced: the state root, the port and the password files, which become a
private temporary directory and a free loopback port. The command gets, for its key:
  CLICKHOUSE_PROVISIONED_URL            http://127.0.0.1:<port>
  CLICKHOUSE_PROVISIONED_DATABASE       its database
  CLICKHOUSE_PROVISIONED_USER           its user
  CLICKHOUSE_PROVISIONED_PASSWORD_FILE  the file the provider created that user's password in
  CLICKHOUSE_PROVISIONED_OTHER_DATABASE another key's database, which holds one table, `control`, with one row
  PONYGIRLS_PROVISIONED_CLICKHOUSE_ROOT the private directory; its file .owned-test-only names the marker and the URL

The server and the command each run in a session of their own; both are killed at the end, whatever happened. A command
that moves its children into further sessions is not followed: the suites this is for do not.
"""
import contextlib
import copy
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

CHILD_TIMEOUT_SECONDS = 3600
MAX_CHILD_TIMEOUT_SECONDS = 86400
EXIT_USAGE = 2
EXIT_TIMEOUT = 124
READY_SECONDS = 120
STOP_SECONDS = 60
MARKER = 'ponygirls-provisioned-clickhouse-test-v1'
PROVIDER = Path(__file__).resolve().parents[1] / 'clickhouse' / 'provider.py'


class Usage(Exception):
    pass


class Terminated(Exception):
    def __init__(self, signum):
        super().__init__(signal.Signals(signum).name)
        self.signum = signum


class Answer:
    """What the server said to one statement: the status, its exception code if it named one, and the body."""
    def __init__(self, status, code, text):
        self.status, self.code, self.text = status, code, text

    @property
    def done(self):
        return self.status == 200 and self.code is None

    def refused(self, *codes):
        """True when the server answered the statement with one of these exception codes."""
        return self.status != 200 and self.code in {str(code) for code in codes}

    def __repr__(self):
        return f'Answer({self.status}, {self.code}, {self.text[:300]!r})'


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def relocated(value, old, new):
    """`value` with every string under the evaluation's state root moved under the real one."""
    if isinstance(value, dict):
        return {name: relocated(item, old, new) for name, item in value.items()}
    if isinstance(value, list):
        return [relocated(item, old, new) for item in value]
    if isinstance(value, str) and (value == old or value.startswith(old + '/')):
        return new + value[len(old):]
    return value


class Lane:
    """One state root of the provider's in a private directory, and the server on it. The manifest and the written
    configuration are the provider's own, moved to the state root `root/state`, to a free port and to password files
    under `root/secrets`; nothing else of them is changed."""
    def __init__(self, root, manifest, provider, state='state'):
        self.root = Path(root)
        # The server is started in the private directory: the script is named from the root.
        self.provider_script = str(Path(provider).resolve())
        self.process = None
        self.state = self.root / state
        self.log = self.root / f'server-{state}.log'
        self.port = free_port()
        self.url = f'http://127.0.0.1:{self.port}'
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self.config = copy.deepcopy(manifest)
        self.config.update(stateDirectory=str(self.state), port=self.port)
        for key, database in self.config['databases'].items():
            database['passwordFile'] = str(self.root / 'secrets' / key)
        written = json.loads(Path(manifest['configuration']).read_text())
        self.written = relocated(written, manifest['stateDirectory'], str(self.state))
        self.written['http_port'] = self.port
        moved = {name for name in written if self.written[name] != written[name]}
        if moved - {'http_port'} != {'access_control_path', 'path'}:
            raise AssertionError(f'only the places of the written configuration may move, moved: {sorted(moved)}')
        self.configuration = self.root / f'configuration-{state}.yaml'
        self.configuration.write_text(json.dumps(self.written) + '\n')
        self.config['configuration'] = str(self.configuration)
        self.manifest = self.root / f'manifest-{state}.json'
        self.write()

    def write(self):
        self.manifest.write_text(json.dumps(self.config))

    def provider(self, *arguments, env=None, timeout=180):
        """The provider's script as the units run it: (exit status, what it printed)."""
        done = subprocess.run([sys.executable, self.provider_script, arguments[0], str(self.manifest), *arguments[1:]],
            stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=timeout, env=dict(os.environ, **(env or {})))
        return done.returncode, done.stdout + done.stderr

    def provision(self, key):
        status, output = self.provider('provision', key)
        if status != 0:
            raise AssertionError(f'provision {key} failed ({status}): {output}\n{self.diagnostics()}')

    def password(self, key):
        return Path(self.config['databases'][key]['passwordFile']).read_text().strip()

    def admin(self):
        return self.config['adminUser'], (self.state / 'admin-password').read_text().strip()

    def start(self):
        """`serve` is init and then the server itself: the process started here becomes the server."""
        with self.log.open('ab') as log:
            self.process = subprocess.Popen([sys.executable, self.provider_script, 'serve', str(self.manifest)], cwd=self.root,
                stdin=subprocess.DEVNULL, stdout=log, stderr=log, start_new_session=True)
        deadline = time.monotonic() + READY_SECONDS
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise AssertionError(f'the server ended while starting ({self.process.returncode})\n{self.diagnostics()}')
            if self.pings():
                return
            time.sleep(0.1)
        raise AssertionError(f'the server did not answer within {READY_SECONDS}s\n{self.diagnostics()}')

    def pings(self):
        try:
            with self.opener.open(self.url + '/ping', timeout=2) as answer:
                return answer.status == 200
        except (urllib.error.URLError, OSError):
            return False

    def running(self):
        return self.process is not None and self.process.poll() is None

    def stop(self):
        """SIGTERM, as a unit stops it; the exit status."""
        self.process.send_signal(signal.SIGTERM)
        status = self.process.wait(timeout=STOP_SECONDS)
        self.process = None
        return status

    def kill(self):
        # The session is the server's own: SIGKILL reaches it and whatever it forked, and only while it is unreaped.
        if self.process is not None and self.process.returncode is None:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(self.process.pid, signal.SIGKILL)
            self.process.wait()
        self.process = None

    def ask(self, user, password, statement, database=None, settings=(), headers=None, body=None):
        """One statement over the HTTP interface. With `body` the statement travels in the address and `body` is its
        rows, as the engine sends an INSERT."""
        query = list(settings) + ([('database', database)] if database else [])
        if body is not None:
            query = [('query', statement)] + query
        named = dict(headers or {})
        if user is not None:
            named['X-ClickHouse-User'] = user
        if password is not None:
            named['X-ClickHouse-Key'] = password
        request = urllib.request.Request(self.url + '/?' + urllib.parse.urlencode(query), data=statement.encode() if body is None else body,
            headers=named, method='POST')
        try:
            with self.opener.open(request, timeout=60) as answer:
                return Answer(answer.status, answer.headers.get('X-ClickHouse-Exception-Code'), answer.read().decode(errors='replace'))
        except urllib.error.HTTPError as refusal:
            return Answer(refusal.code, refusal.headers.get('X-ClickHouse-Exception-Code'), refusal.read().decode(errors='replace'))

    def as_admin(self, statement):
        answer = self.ask(*self.admin(), statement)
        if not answer.done:
            raise AssertionError(f'the administrator\'s statement failed: {answer}')
        return answer.text.strip()

    def as_key(self, key, statement, **named):
        database = self.config['databases'][key]
        return self.ask(database['user'], self.password(key), statement, database['name'], **named)

    def diagnostics(self):
        return self.log.read_text(errors='replace')[-6000:] if self.log.exists() else '(no server log)'


def fixture_manifest():
    path = os.environ.get('PONYGIRLS_CLICKHOUSE_MANIFEST')
    if not path:
        raise Usage('PONYGIRLS_CLICKHOUSE_MANIFEST must name the provider\'s manifest (nix develop .#backend sets it)')
    return json.loads(Path(path).read_text())


def parse_arguments(arguments):
    timeout, key, withheld = CHILD_TIMEOUT_SECONDS, None, None
    while arguments and arguments[0].startswith('--'):
        option, _, value = arguments[0].partition('=')
        if option == '--child-timeout-seconds' and value.isascii() and value.isdecimal() and 1 <= int(value) <= MAX_CHILD_TIMEOUT_SECONDS:
            timeout = int(value)
        elif option == '--key' and value:
            key = value
        elif option == '--withhold' and value:
            withheld = value
        else:
            raise Usage(f'unknown or malformed option {arguments[0]!r}')
        arguments = arguments[1:]
    if not arguments:
        raise Usage('a command is required')
    return timeout, key, withheld, arguments


def stop_session(child):
    """TERM, then KILL, to the session the command was started in."""
    for signum in (signal.SIGTERM, signal.SIGKILL):
        with contextlib.suppress(ProcessLookupError):
            os.killpg(child.pid, signum)
        try:
            child.wait(timeout=15)
        except subprocess.TimeoutExpired:
            continue
        # The leader is reaped; whatever stayed in its group is ended without a second wait.
        with contextlib.suppress(ProcessLookupError):
            os.killpg(child.pid, signal.SIGKILL)
        return


def main(child_timeout, key, withheld, command):
    os.umask(0o077)
    manifest = fixture_manifest()
    provider = Path(os.environ.get('PONYGIRLS_CLICKHOUSE_PROVIDER', PROVIDER))
    keys = sorted(manifest['databases'])
    first = keys[0] if key is None and keys else key
    if first not in keys or len(keys) < 2:
        raise Usage('the manifest needs the key the command works in and another one')
    other = next(name for name in keys if name != first)
    root = Path(tempfile.mkdtemp(prefix='ponygirls-provisioned-ch-'))
    lane = Lane(root, manifest, provider)
    child = None
    try:
        lane.start()
        for name in keys:
            lane.provision(name)
        # What the other key holds, made as that key's user: the command's user must reach none of it.
        for statement in ('CREATE TABLE control(seq UInt64, body String) ENGINE = MergeTree ORDER BY seq', "INSERT INTO control VALUES (1, 'of another key')"):
            answer = lane.as_key(other, statement)
            if not answer.done:
                raise AssertionError(f'the other key could not prepare its own database: {answer}')
        database = lane.config['databases'][first]
        if withheld is not None:
            target = '' if withheld.startswith('TABLE ENGINE ON ') else f' ON `{database["name"]}`.*'
            lane.as_admin(f'REVOKE {withheld}{target} FROM `{database["user"]}`')
            print(f'with-provisioned-clickhouse: {withheld} withheld from {database["user"]}', file=sys.stderr, flush=True)
        (root / '.owned-test-only').write_text(f'{MARKER} {lane.url}\n')
        env = dict(os.environ, CLICKHOUSE_PROVISIONED_URL=lane.url, CLICKHOUSE_PROVISIONED_DATABASE=database['name'],
            CLICKHOUSE_PROVISIONED_USER=database['user'], CLICKHOUSE_PROVISIONED_PASSWORD_FILE=database['passwordFile'],
            CLICKHOUSE_PROVISIONED_OTHER_DATABASE=lane.config['databases'][other]['name'], PONYGIRLS_PROVISIONED_CLICKHOUSE_ROOT=str(root))
        child = subprocess.Popen(command, env=env, start_new_session=True)
        try:
            return child.wait(timeout=child_timeout)
        except subprocess.TimeoutExpired:
            return EXIT_TIMEOUT
    finally:
        if child is not None:
            stop_session(child)
        lane.kill()
        shutil.rmtree(root, ignore_errors=True)


def raise_terminated(signum, frame):
    # Once: a second signal must not cut the cleanup short.
    for termination in (signal.SIGTERM, signal.SIGINT):
        signal.signal(termination, signal.SIG_IGN)
    raise Terminated(signum)


if __name__ == '__main__':
    try:
        arguments = parse_arguments(sys.argv[1:])
        for termination in (signal.SIGTERM, signal.SIGINT):
            signal.signal(termination, raise_terminated)
        status = main(*arguments)
    except Usage as usage:
        print(f'with-provisioned-clickhouse: {usage}', file=sys.stderr)
        status = EXIT_USAGE
    except Terminated as terminated:
        status = 128 + terminated.signum
    sys.exit(status)
