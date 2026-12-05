"""The dashboard's Search view (cards) in real Chromium against the actual server, an owned database and a controlled
embedding endpoint: idle state, catalogue pages and ranked hits as cards, the List / Cards switch, when a ranked
query runs, state kept across an artifact page, and the wording of mode summary, fallback, pending note and refusal.

Behavioral-Active / Effectual-GoodCommunication. No live provider; all content is synthetic.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import time
import unittest

from manure.client import ManureClient, ManureError
from target_server import OwnedDatabase, TargetServer
import browser_fixtures as bf
# The module, not its names: a TestCase imported by name would be collected again from this module.
import test_target_search as retrieval_fixture

# More hits than the list's page of 25 and fewer than MAX_LIST_LIMIT, which differs from the server's default of 200.
RECORDS = 30
MAX_LIST_LIMIT = 40
INDEXING_DEADLINE_S = 120
SHOWCASE_NAME = '<img src=x onerror=alert(1)> hayneedle showcase'
SHOWCASE_EXPIRES_IN_DAYS = 12
SHOWCASE = {'name': SHOWCASE_NAME, 'tags': ['cardfix', 'hayneedle-tag', 'Release'], 'hostname': 'hayneedle-host',
            'projectPath': '/work/hayneedle', 'files': 2, 'expiresInDays': SHOWCASE_EXPIRES_IN_DAYS}
QUERY_PREFIX = 'query: '


class Fixture:
    """A server with its database, data root and one human who can sign in; `embedding` is the endpoint or None."""

    def __init__(self, embedding):
        self.tmp = tempfile.TemporaryDirectory(prefix='manure-search-cards-')
        root = Path(self.tmp.name)
        data = root / 'data'
        data.mkdir(mode=0o700)
        self.identity = bf._make_identity(self.tmp.name)
        self.database = None
        self.server = None
        try:
            self.database = OwnedDatabase(self.tmp.name)
            config = {'data_dir': str(data), 'api_origin': 'http://127.0.0.1:0', 'listen_address': '127.0.0.1', 'port': 0,
                      'content_mode': 'subdomain', 'content_suffix': bf.SEPARATE_SUFFIX, 'loopback_dev': True, 'chunk_bytes': 262144, 'sweep_interval_s': 3600,
                      'dashboard_dir': bf.DASHBOARD_DIR, 'unlock_shell_dir': None, 'embedding': embedding,
                      'max_list_limit': MAX_LIST_LIMIT, 'rate_limit_per_min': 10000, 'login_rate_per_min_per_ip': 1000,
                      'users': [{'id': 'search-manager', 'type': 'human', 'enabled': True, 'login': self.identity.login,
                                 'passwordHashFile': self.identity.password_hash_file,
                                 'tokens': [{'id': 'primary', 'hashFile': self.identity.hash_file}]}]}
            self.server = TargetServer(config, self.tmp.name, owned_database=self.database, close_database=False)
            self.client = ManureClient(self.server.api_url, token=self.identity.token, cache_dir=str(root / 'cache'))
        except BaseException:
            self.close()
            raise

    def upload(self, name, kind, visibility, files, *, tags, hostname, project_path, expires_in_s, publish):
        entries = [{'kind': 'file', 'path': path, 'size': len(blob), 'sha256': hashlib.sha256(blob).hexdigest()} for path, blob in sorted(files.items())]
        artifact = self.client.init_upload(name, kind, visibility, entries, expires_in_s, tags=tags, hostname=hostname, project_path=project_path)['artifact_id']
        if publish:
            for path, blob in sorted(files.items()):
                self.client.put_chunk(artifact, path, 0, blob)
            self.client.publish(artifact)
        return artifact

    def browser(self, stage):
        payload = {'base': self.server.api_url, 'login': self.identity.login, 'loginPassword': self.identity.password,
                   'userId': 'search-manager', 'stage': stage, 'records': RECORDS, 'maxListLimit': MAX_LIST_LIMIT, 'showcase': SHOWCASE,
                   'core': bf.playwright_core_path(), 'browser': bf.chromium_bin()}
        result = subprocess.run([bf.node_bin(), str(Path(__file__).resolve().parent / 'browser/search-cards.mjs')],
                                input=json.dumps(payload).encode(), capture_output=True, timeout=300)
        report = json.loads(result.stdout or b'[]')
        return result, report

    def close(self):
        try:
            if self.server is not None:
                self.server.close()
        finally:
            try:
                if self.database is not None:
                    self.database.close()
            finally:
                self.tmp.cleanup()


class SearchCardsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.model = retrieval_fixture.ControlledEmbedding()
        cls.model.slow_document_once = 0
        cls.addClassCleanup(cls.model.close)
        # An empty credential file (mode 0600 as created): the controlled endpoint takes no authorization.
        credential = tempfile.NamedTemporaryFile(prefix='manure-search-cards-credential-')
        cls.addClassCleanup(credential.close)
        endpoint = {'operationUrl': cls.model.url, 'model': 'fixture-model', 'revision': 'immutable-cards-v1', 'dimensions': 3, 'sendDimensions': True,
                    'documentPrefix': 'doc: ', 'queryPrefix': QUERY_PREFIX, 'normalization': 'cosine', 'credentialFile': credential.name,
                    'deadlineMs': 10000, 'maxResponseBytes': 65536, 'maxBatch': 8, 'maxInputBytes': 16384, 'maxRequestBytes': 65536,
                    'maxConcurrent': 2, 'maxQueued': 4, 'batchSize': 8, 'leaseSeconds': 30, 'pollIntervalMs': 100}
        cls.fix = Fixture(endpoint)
        cls.addClassCleanup(cls.fix.close)
        for index in range(RECORDS):
            cls.fix.upload(f'cardfix-{index:02} hayneedle', 'file', ('internal', 'external', 'public')[index % 3], {'note.txt': b'x'},
                           tags=['cardfix'], hostname=None, project_path=None, expires_in_s=None, publish=True)
        cls.fix.upload(SHOWCASE_NAME, 'dir', 'external', {'catalogue/hayneedle.bin': b'synthetic', 'docs/readme.md': b'# synthetic\n'},
                       tags=SHOWCASE['tags'], hostname=SHOWCASE['hostname'], project_path=SHOWCASE['projectPath'],
                       expires_in_s=SHOWCASE_EXPIRES_IN_DAYS * 86400, publish=True)
        # Unfinished, with a tag, a hostname and a project path far wider than a narrow window.
        cls.fix.upload('cardfix-unfinished', 'file', 'internal', {'note.txt': b'x'}, tags=['cardfix-unfinished', 't' * 120],
                       hostname='h' * 200, project_path='/' + 'p' * 300, expires_in_s=None, publish=False)
        # Published and indexed like the others, then past its expiry: only expired:true lists it.
        expired = cls.fix.upload('cardfix-expired', 'file', 'internal', {'note.txt': b'x'}, tags=['cardfix-expired'], hostname=None, project_path=None,
                                 expires_in_s=None, publish=True)
        cls.await_indexed(RECORDS + 2)
        cls.fix.database.set_artifact_expiry(expired, int(time.time()) - 1)
        cls.await_indexed(RECORDS + 1)

    @classmethod
    def await_indexed(cls, hits):
        """Waits, within a bounded deadline, until a hybrid search ranks `hits` artifacts and none is left unindexed."""
        deadline = time.monotonic() + INDEXING_DEADLINE_S
        page = None
        while time.monotonic() < deadline:
            try:
                page = cls.fix.client.search('hayneedle', 'hybrid', limit=MAX_LIST_LIMIT)
                if len(page['hits']) == hits and page['pending'] == 0:
                    return
            except ManureError as error:
                if error.code != 'search-unavailable':
                    raise
            time.sleep(.2)
        raise AssertionError(f'indexing did not settle before the deadline: {None if page is None else (len(page["hits"]), page["pending"])}')

    def query_calls(self):
        return sum(1 for call in self.model.snapshot() if all(text.startswith(QUERY_PREFIX) for text in call['inputs']))

    def run_stage(self, fixture, stage, checks):
        result, report = fixture.browser(stage)
        self.assertEqual(result.returncode, 0, [check for check in report if not check['ok']] or result.stderr.decode()[-2000:])
        self.assertEqual(len(report), checks)
        for check in report:
            print('ok - ' + check['name'])
        return report

    def test_search_view_with_the_provider_available(self):
        before = self.query_calls()
        report = self.run_stage(self.fix, 'provider', 11)
        # The provider embedded a query only for a Search the browser sent in a semantic or hybrid mode: nothing reached it
        # for an address, a draft, a restored view or a lexical request.
        embedded = sum(check['embeddedSearches'] for check in report)
        calls = self.query_calls() - before
        self.assertGreater(calls, 0)
        self.assertLessEqual(calls, embedded)

    def test_a_defaulted_hybrid_falls_back_during_a_provider_outage(self):
        self.model.fail_all = True
        self.addCleanup(setattr, self.model, 'fail_all', False)
        self.run_stage(self.fix, 'outage', 1)

    def test_unindexed_items_are_noted(self):
        # The class fixture is as before once the item is gone and nothing is left unindexed.
        self.addCleanup(self.await_indexed, RECORDS + 1)
        self.model.fail_documents = True
        self.addCleanup(setattr, self.model, 'fail_documents', False)
        item = self.fix.upload('unindexed-item', 'file', 'internal', {'unindexed.txt': b'unindexed'}, tags=[], hostname=None, project_path=None,
                               expires_in_s=None, publish=True)
        self.addCleanup(self.fix.client.delete, item)
        self.run_stage(self.fix, 'pending', 1)

    def test_without_a_provider_an_explicit_mode_is_refused_and_text_runs_lexically(self):
        fixture = Fixture(None)
        self.addCleanup(fixture.close)
        fixture.upload('lexical hayneedle', 'file', 'internal', {'note.txt': b'x'}, tags=[], hostname=None, project_path=None, expires_in_s=None, publish=True)
        self.run_stage(fixture, 'no-provider', 1)


if __name__ == '__main__':
    unittest.main()
