"""The Models view of the dashboard (shared/models-web) in real Chromium against the actual server, an owned database
and a controlled embedding endpoint: the entry in the user menu and the server's one question behind it, the view
over the workspace and back, an address that begins #models, the shared module's own scenario, a lexical-only
server, and last what the server's loop recorded, for which the script waits one minute boundary of the real clock
(browser/models.mjs).

Behavioral-Active / Effectual-GoodCommunication. No live provider; all content is synthetic.
"""
from __future__ import annotations

import json
from pathlib import Path
import subprocess
import tempfile
import time
import unittest

from manure.client import ManureError
import browser_fixtures as bf
# The modules, not their names: a TestCase imported by name would be collected again from this module.
import test_browser_search as search_fixture
import test_target_search as retrieval_fixture

# A catalogue that is complete on its first page of 25 and taller than the window of the navigation scenario.
RECORDS = 20
INDEXING_DEADLINE_S = 120
MODEL = 'fixture-model'
# The checks of browser/models.mjs.
CHECKS = 8
# The script's run. Its last scenario ends within 90 s, one outer bound of the whole of it (browser/models.mjs,
# RECORDED_POINT_MS); of the seven before it one waits for the view module's own deadline of a request (15 s), and
# the others for nothing but the page, as the scenarios of the other browser cases do.
SCRIPT_TIMEOUT_S = 300


class ModelsViewTests(unittest.TestCase):
    def test_the_models_view_of_the_dashboard(self):
        model = retrieval_fixture.ControlledEmbedding()
        model.slow_document_once = 0
        self.addCleanup(model.close)
        # An empty credential file (mode 0600 as created): the controlled endpoint takes no authorization.
        credential = tempfile.NamedTemporaryFile(prefix='manure-models-credential-')
        self.addCleanup(credential.close)
        endpoint = {'operationUrl': model.url, 'model': MODEL, 'revision': 'immutable-models-view-v1', 'dimensions': 3, 'sendDimensions': True,
                    'documentPrefix': 'doc: ', 'queryPrefix': search_fixture.QUERY_PREFIX, 'normalization': 'cosine', 'credentialFile': credential.name,
                    'deadlineMs': 10000, 'maxResponseBytes': 65536, 'maxBatch': 8, 'maxInputBytes': 16384, 'maxRequestBytes': 65536,
                    'maxConcurrent': 2, 'maxQueued': 4, 'batchSize': 8, 'leaseSeconds': 30, 'pollIntervalMs': 100}
        configured = search_fixture.Fixture(endpoint)
        self.addCleanup(configured.close)
        lexical_only = search_fixture.Fixture(None)
        self.addCleanup(lexical_only.close)
        for index in range(RECORDS):
            configured.upload(f'models-{index:02} hayneedle', 'file', 'internal', {'note.txt': b'x'}, tags=[], hostname=None, project_path=None,
                              expires_in_s=None, publish=True)
        lexical_only.upload('lexical hayneedle', 'file', 'internal', {'note.txt': b'x'}, tags=[], hostname=None, project_path=None, expires_in_s=None, publish=True)
        # Every artifact is embedded, and a query was embedded for it, before the browser opens: the server's loop writes
        # these calls and this index at its next minute boundary.
        deadline = time.monotonic() + INDEXING_DEADLINE_S
        page = None
        while True:
            try:
                page = configured.client.search('hayneedle', 'hybrid', limit=search_fixture.MAX_LIST_LIMIT)
                if len(page['hits']) == RECORDS and page['pending'] == 0:
                    break
            except ManureError as error:
                if error.code != 'search-unavailable':
                    raise
            if time.monotonic() >= deadline:
                self.fail(f'indexing did not settle before the deadline: {None if page is None else (len(page["hits"]), page["pending"])}')
            time.sleep(.2)
        def sign_in(fixture):
            return {'base': fixture.server.api_url, 'login': fixture.identity.login, 'loginPassword': fixture.identity.password}
        payload = {'configured': sign_in(configured), 'lexicalOnly': sign_in(lexical_only), 'userId': 'search-manager', 'records': RECORDS, 'model': MODEL,
                   'core': bf.playwright_core_path(), 'browser': bf.chromium_bin()}
        result = subprocess.run([bf.node_bin(), str(Path(__file__).resolve().parent / 'browser/models.mjs')],
                                input=json.dumps(payload).encode(), capture_output=True, timeout=SCRIPT_TIMEOUT_S)
        report = json.loads(result.stdout or b'[]')
        self.assertEqual(result.returncode, 0, [check for check in report if not check['ok']] or result.stderr.decode()[-2000:])
        self.assertEqual(len(report), CHECKS)
        for check in report:
            print('ok - ' + check['name'])


if __name__ == '__main__':
    unittest.main()
