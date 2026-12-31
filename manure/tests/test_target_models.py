"""The Models view in the actual JVM/native application: the loop that `serve` runs beside its sweeper and its
indexing worker, on the process's own clock, and the routes of the process.

Actual application + least-privilege PG + controlled embedding HTTP, as test_target_search. A server that is stopped
writes the minute in progress, so the case waits for no minute boundary. No live provider; all content is synthetic.
"""
from __future__ import annotations

import hashlib
import http.client
import json
from pathlib import Path
import tempfile
import time
import unittest
from urllib.parse import urlsplit

from browser_fixtures import shared_ueba
from manure import auth as A, current_protocol as cp
from manure.client import ManureClient
from target_server import OwnedDatabase,TargetServer
# The module, not its names: a TestCase imported by name would be collected again from this module.
import test_target_search as retrieval_fixture

INDEXING_DEADLINE_S=60
DOCUMENT_PREFIX='doc: '
QUERY_PREFIX='query: '
MINUTES='pony_retrieval_model_minutes'
VIEW=('/api/models/v1','/api/models/v1/history/1h')


class TargetModelsTests(unittest.TestCase):
    def test_a_stopped_server_leaves_its_calls_in_the_store_and_its_view_answers_no_token(self):
        with tempfile.TemporaryDirectory(prefix='manure-target-models-') as tmp:
            root=Path(tmp);data=root/'data';data.mkdir(mode=0o700)
            token=A.generate_token();hashfile=root/'operator.digest';hashfile.write_text(A.sha256_hex(token)+'\n');hashfile.chmod(0o600)
            credential=root/'empty-model-credential';credential.write_text('');credential.chmod(0o600)
            model=retrieval_fixture.ControlledEmbedding();model.slow_document_once=0
            database=OwnedDatabase(tmp)
            endpoint={'operationUrl':model.url,'model':'fixture-model','revision':'immutable-models-v1','dimensions':3,'sendDimensions':True,
                'documentPrefix':DOCUMENT_PREFIX,'queryPrefix':QUERY_PREFIX,'normalization':'cosine','credentialFile':str(credential),
                'deadlineMs':10000,'maxResponseBytes':65536,'maxBatch':8,'maxInputBytes':16384,'maxRequestBytes':65536,
                'maxConcurrent':2,'maxQueued':4,'batchSize':8,'leaseSeconds':30,'pollIntervalMs':100}
            config={'data_dir':str(data),'api_origin':'http://127.0.0.1:0','listen_address':'127.0.0.1','port':0,
                'content_mode':'path','content_suffix':'','loopback_dev':True,'chunk_bytes':262144,'sweep_interval_s':3600,
                'dashboard_dir':None,'unlock_shell_dir':None,'embedding':endpoint,
                'users':[{'id':'models-manager','type':'human','tokens':[{'id':'primary','hashFile':str(hashfile)}]}]}
            server=None
            try:
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                client=ManureClient(server.api_url,token=token,cache_dir=str(root/'cache'))
                blob=b'synthetic'
                artifact=client.init_upload('models hayneedle','file','internal',
                    [{'kind':'file','path':'note.txt','size':len(blob),'sha256':hashlib.sha256(blob).hexdigest()}],None)['artifact_id']
                client.put_chunk(artifact,'note.txt',0,blob);client.publish(artifact)
                deadline=time.monotonic()+INDEXING_DEADLINE_S
                while True:
                    page=client.search('hayneedle','semantic')
                    if len(page['hits'])==1 and page['pending']==0:break
                    if time.monotonic()>=deadline:self.fail('indexing did not settle before the bounded deadline')
                    time.sleep(.1)
                # The view answers a browser session only: a token is refused as nobody is, in the server's own envelope.
                origin=urlsplit(server.api_url)
                for credential_headers in ({'Authorization':'Bearer '+token},{}):
                    for path in VIEW:
                        connection=http.client.HTTPConnection(origin.hostname,origin.port,timeout=10)
                        try:
                            connection.request('GET',path,headers={'Accept':cp.UEBA_MEDIA_TYPE,**credential_headers})
                            response=connection.getresponse();self.assertEqual(response.getheader('Content-Type'),cp.UEBA_MEDIA_TYPE)
                            body=json.loads(shared_ueba('GET',path,response.read(65536),response.status))
                        finally:connection.close()
                        self.assertEqual((response.status,body['result']['Error']['failure']['code']),(401,'Unauthorized'),path)
                calls=model.snapshot()
                documents=sum(1 for call in calls if all(text.startswith(DOCUMENT_PREFIX) for text in call['inputs']))
                queries=sum(1 for call in calls if all(text.startswith(QUERY_PREFIX) for text in call['inputs']))
                self.assertEqual((documents,len(calls)-documents-queries),(1,0),'one batch of the artifact\'s name and path, and queries')
                # TERM: the loop is cancelled with the server's other loops and writes what its recorder holds, the
                # minute in progress, while the store is still open.
                server.close();server=None
                written=database.runtime_sql(f"SELECT series||'='||sum(value) FROM {MINUTES} "
                    "WHERE series IN ('embedding/documents/completed','embedding/queries/completed') GROUP BY series ORDER BY series")
                self.assertEqual(written.splitlines(),[f'embedding/documents/completed={documents}',f'embedding/queries/completed={queries}'],
                    'every call the embedding service answered is a completed call of its purpose in the stored minutes')
                self.assertEqual(database.runtime_sql(f'SELECT count(DISTINCT writer) FROM {MINUTES}'),'1','one process wrote')
            finally:
                try:
                    if server is not None:server.close()
                finally:
                    try:database.close()
                    finally:model.close()


if __name__ == '__main__':
    unittest.main()
