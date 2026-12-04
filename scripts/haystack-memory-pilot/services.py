"""A disposable Haystack server for one run: its own database on the owned PostgreSQL cluster of the batch, the
native executable of the runtime file, two agent accounts (the subject's and the experimenter's), and a client for
seeding and for reading the whole store back.

Must run under the repository's `with-service-postgres` wrapper: the cluster is the wrapper's, and so is the
helper that creates and drops a database (HAYSTACK_TEST_PROVISION_COMMAND). Nothing here contacts another
Haystack server: the base URL is always the loopback port this module chose.
"""
import hashlib
import json
import os
import secrets
import socket
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ACTIVITY_PROJECT = 'agent-activity'
SUBJECT_USER = 'agent'
AUDIT_USER = 'auditor'
API_VERSION = '1.0.0'
MCP_PROTOCOL = '2025-11-25'
HEAP_MB = 256
READY_SECONDS = 60
INDEX_SECONDS = 60
EMBEDDING_DIMENSIONS = 256
PAGE = 100


def uuid7():
    value = (int(time.time() * 1000) << 80) | int.from_bytes(os.urandom(10), 'big')
    value = (value & ~(0xf << 76)) | (7 << 76)
    value = (value & ~(3 << 62)) | (2 << 62)
    return str(uuid.UUID(int=value))


def free_port():
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        return probe.getsockname()[1]


class Fault(Exception):
    def __init__(self, status, body):
        super().__init__(f'{status} {body}')
        self.status, self.body = status, body


class Haystack:
    def __init__(self, directory, runtime, repository, embedding_url):
        self.directory = Path(directory)
        self.runtime, self.repository, self.embedding_url = runtime, Path(repository), embedding_url
        self.process = None
        self.database = None
        self.tokens = {SUBJECT_USER: secrets.token_urlsafe(32), AUDIT_USER: secrets.token_urlsafe(32)}
        self.port = None

    @property
    def base(self):
        return f'http://127.0.0.1:{self.port}'

    def _helper(self, *arguments):
        helper = os.environ['HAYSTACK_TEST_PROVISION_COMMAND']
        done = subprocess.run([helper, *arguments], check=True, capture_output=True, timeout=60)
        return json.loads(done.stdout)

    def start(self):
        if os.environ.get('HAYSTACK_OWNED_TEST_DB') != '1': raise RuntimeError('run under with-service-postgres')
        self.directory.mkdir(parents=True, exist_ok=True)
        os.chmod(self.directory, 0o700)
        name = 'haystack_p' + secrets.token_hex(8)
        provisioned = self._helper(name)
        self.database = name
        for user, token in self.tokens.items():
            path = self.directory / f'{user}.sha'
            path.write_text(hashlib.sha256(token.encode('ascii')).hexdigest() + '\n')
            os.chmod(path, 0o600)
        credential = self.directory / 'embedding-key'
        credential.write_text('')
        os.chmod(credential, 0o600)
        self.port = free_port()
        config = json.loads((self.repository / 'haystack/docs/scala-config.example.json').read_text())
        config.update(listenPort=self.port, webRoot=None, authReloadMs=1000)
        config['database'].update(provisioned)
        config['auth'].update(
            activityProjectId=ACTIVITY_PROJECT, cookieSecure=False, allowedHosts=['127.0.0.1', 'localhost'],
            allowedOrigins=[self.base], insecureHttpOrigins=[], rateLimit={'windowMs': 60000, 'max': 100000},
            users=[{'id': user, 'type': 'agent', 'displayName': user.capitalize(), 'enabled': True,
                    'tokens': [{'id': 'default', 'hashFile': str(self.directory / f'{user}.sha')}]} for user in self.tokens])
        config['retrieval'].update(embedding={
            'operationUrl': self.embedding_url, 'model': 'hashed-bag-of-words', 'revision': 'pilot-1',
            'dimensions': EMBEDDING_DIMENSIONS, 'sendDimensions': False, 'documentPrefix': '', 'queryPrefix': '',
            'normalization': 'cosine', 'credentialFile': str(credential), 'deadlineMs': 5000,
            'maxResponseBytes': 4194304, 'maxBatch': 16, 'maxInputBytes': 16384, 'maxRequestBytes': 262144})
        path = self.directory / 'config.json'
        path.write_text(json.dumps(config))
        os.chmod(path, 0o600)
        self.log = open(self.directory / 'server.log', 'wb')
        self.process = subprocess.Popen([f"{self.runtime['haystack']}/bin/haystack-server", f'-Xmx{HEAP_MB}m', 'serve', str(path)],
                                        stdout=self.log, stderr=subprocess.STDOUT, cwd=self.directory)
        deadline = time.monotonic() + READY_SECONDS
        while time.monotonic() < deadline:
            if self.process.poll() is not None: raise RuntimeError(f'server exited: {(self.directory / "server.log").read_text()[-2000:]}')
            if b'haystack: ready' in (self.directory / 'server.log').read_bytes():
                try:
                    with urllib.request.urlopen(self.base + '/api/v1/health', timeout=5) as response:
                        if response.status == 200: return self
                except OSError:
                    pass
            time.sleep(0.1)
        raise RuntimeError('server readiness deadline')

    def stop(self):
        if self.process is not None and self.process.poll() is None:
            self.process.terminate()
            try: self.process.wait(timeout=15)
            except subprocess.TimeoutExpired: self.process.kill(); self.process.wait()
        if self.process is not None: self.log.close()
        if self.database is not None:
            self._helper('--drop', self.database)
            self.database = None

    def call(self, route, body, user=AUDIT_USER, method='POST'):
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + route, data=data, method=method, headers={
            'Content-Type': 'application/json', 'X-Haystack-Version': API_VERSION, 'Authorization': 'Bearer ' + self.tokens[user]})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return json.loads(response.read())
        except urllib.error.HTTPError as error:
            raise Fault(error.code, error.read().decode('utf-8', 'replace')) from None

    def instructions(self):
        """The `instructions` the server's MCP endpoint sends at initialisation."""
        body = {'jsonrpc': '2.0', 'id': 1, 'method': 'initialize',
                'params': {'protocolVersion': MCP_PROTOCOL, 'capabilities': {}, 'clientInfo': {'name': 'pilot', 'version': '0'}}}
        request = urllib.request.Request(self.base + '/mcp', data=json.dumps(body).encode(), headers={
            'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream',
            'Authorization': 'Bearer ' + self.tokens[AUDIT_USER]})
        with urllib.request.urlopen(request, timeout=30) as response:
            return json.loads(response.read())['result']['instructions']

    def put(self, key, document, expected=0, user=SUBJECT_USER):
        return self.call('/api/v1/put', {'key': key, 'document': {'json': json.dumps(document, ensure_ascii=False)},
                                         'expectedRevision': expected, 'requestId': uuid7()}, user)

    def wait_indexed(self):
        """Until ranked retrieval has a publication for every current revision (pending is "0")."""
        deadline = time.monotonic() + INDEX_SECONDS
        while time.monotonic() < deadline:
            try:
                result = self.call('/api/v1/retrieve', {'query': 'anything', 'mode': 'Hybrid', 'project': None,
                                                        'includeArchived': True, 'offset': 0, 'limit': 1})
                if result.get('pending') == '0': return
            except Fault as fault:
                if fault.status != 503: raise
            time.sleep(0.2)
        raise RuntimeError('indexing deadline')

    def dump(self):
        """Every record with its current document, metadata and revision list, archived ones included."""
        summaries, cursor = [], None
        while True:
            page = self.call('/api/v1/search', {'query': 'archived:all', 'project': None, 'limit': PAGE, 'cursor': cursor,
                                                'sort': {'field': 'key', 'direction': 'asc'}})
            summaries += page['items']
            cursor = page.get('cursor')
            if not cursor: break
        records = {}
        for summary in summaries:
            key = summary['key']
            item = self.call('/api/v1/get', {'key': key, 'revision': None})
            history = self.call('/api/v1/history', {'key': key})
            earlier = {}
            for revision in history['revisions']:
                if revision['revision'] != item['revision']:
                    old = self.call('/api/v1/get', {'key': key, 'revision': revision['revision']})
                    earlier[str(revision['revision'])] = json.loads(old['document']['json'])
            records[key] = {'revision': item['revision'], 'document': json.loads(item['document']['json']),
                            'metadata': item.get('metadata'), 'revisions': history['revisions'], 'earlier': earlier}
        return records
