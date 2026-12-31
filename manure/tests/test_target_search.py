"""Actual JVM/native application + least-privilege PG + controlled embedding HTTP.

No live provider, no content extraction: deliberately synthetic payload secrets
must never enter model requests. Slow document IO exceeds a three-second durable
lease, exercising the application's shared worker heartbeat and root lifecycle.
"""
from __future__ import annotations

import hashlib
import http.client
import http.server
import json
import math
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import time
import unittest
from uuid import uuid4

from manure import auth as A,current_protocol as cp
from manure.client import ManureClient,ManureError
from target_server import OwnedDatabase,TargetServer
import browser_fixtures as bf

# Below the slow query's five-second model delay, above its start latency.
EXPIRY_LEAD_S=4


def space_id(manifest):
    """The id of a manifest: that of its embedding space, as every reader derives it."""
    descriptor=['embedding-space-v2']+[manifest[key] for key in ('model','revision','dimensions','sendDimensions','queryPrefix','documentPrefix','normalization')]
    return hashlib.sha256(json.dumps(descriptor,separators=(',',':'),ensure_ascii=False).encode()).hexdigest()


class ControlledEmbedding:
    """`manifest` None: an endpoint that reports nothing, for a declared identity. Set: the service publishes it at
    `manifest_url` and stamps every answer with its id; a test changes what it serves by assigning another."""
    def __init__(self):
        self.lock=threading.Lock();self.calls=[];self.document_started=threading.Event();self.query_started=threading.Event()
        self.fail_documents=False;self.fail_all=False;self.slow_document_once=4.0;self.slow_query_once=0
        self.manifest=None
        owner=self
        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version='HTTP/1.1'
            def log_message(self,*args):pass
            def do_GET(self):
                with owner.lock:manifest=owner.manifest
                if self.path!='/v1/embedding-manifest' or manifest is None:
                    self.send_error(404);return
                payload=json.dumps(manifest).encode()
                self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(payload)))
                self.end_headers();self.wfile.write(payload)
            def do_POST(self):
                length=int(self.headers.get('Content-Length','0'))
                if self.path!='/v1/embeddings' or not 0<length<=65536:
                    self.send_error(400);return
                value=json.loads(self.rfile.read(length))
                inputs=value['input'];document=all(s.startswith('doc: ') for s in inputs)
                with owner.lock:
                    owner.calls.append({'model':value['model'],'inputs':list(inputs),'authorization':self.headers.get('Authorization')})
                    manifest=owner.manifest
                    failure=owner.fail_all or owner.fail_documents and document
                    delay=(owner.slow_document_once if document else owner.slow_query_once) if not failure else 0
                    if delay:
                        if document:owner.slow_document_once=0
                        else:owner.slow_query_once=0
                if document:owner.document_started.set()
                else:owner.query_started.set()
                if delay:time.sleep(delay)
                if failure:
                    payload=b'{"error":"controlled fixture outage"}';status=503
                else:
                    vectors=[{'index':i,'embedding':[.125,1.0,0.0] if 'catalogue/hayneedle.bin' in text.lower() else [1.0,.125,0.0] if 'hayneedle' in text.lower() else [.125,1.0,.25]} for i,text in enumerate(inputs)]
                    payload=json.dumps({'data':list(reversed(vectors))}).encode();status=200
                try:
                    self.send_response(status);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(payload)))
                    if manifest is not None and status==200:self.send_header('X-Embedding-Space',space_id(manifest))
                    self.end_headers();self.wfile.write(payload)
                except (BrokenPipeError,ConnectionResetError):pass
        self.http=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler)
        self.http.daemon_threads=True
        self.thread=threading.Thread(target=self.http.serve_forever,daemon=True);self.thread.start()
        self.url=f'http://127.0.0.1:{self.http.server_port}/v1/embeddings'
        self.manifest_url=f'http://127.0.0.1:{self.http.server_port}/v1/embedding-manifest'
    def snapshot(self):
        with self.lock:return list(self.calls)
    def close(self):
        self.http.shutdown();self.http.server_close();self.thread.join(timeout=5)
        if self.thread.is_alive():raise RuntimeError('owned model fixture shutdown deadline')


class TargetSearchTests(unittest.TestCase):
    def test_metadata_only_heartbeat_publication_modes_outage_and_profile_space(self):
        with tempfile.TemporaryDirectory(prefix='manure-target-search-') as tmp:
            root=Path(tmp);data=root/'data';data.mkdir(mode=0o700)
            token=A.generate_token();hashfile=root/'operator.digest';hashfile.write_text(A.sha256_hex(token)+'\n');hashfile.chmod(0o600)
            credential=root/'empty-model-credential';credential.write_text('');credential.chmod(0o600)
            model=ControlledEmbedding();database=OwnedDatabase(tmp)
            endpoint={'operationUrl':model.url,'model':'fixture-model','revision':'immutable-v1','dimensions':3,'sendDimensions':True,
                'documentPrefix':'doc: ','queryPrefix':'query: ','normalization':'cosine','credentialFile':str(credential),
                'deadlineMs':10000,'maxResponseBytes':65536,'maxBatch':8,'maxInputBytes':16384,'maxRequestBytes':65536,
                'maxConcurrent':2,'maxQueued':4,'batchSize':1,'leaseSeconds':3,'pollIntervalMs':500}
            config={'data_dir':str(data),'api_origin':'http://127.0.0.1:0','listen_address':'127.0.0.1','port':0,
                'content_mode':'path','content_suffix':'','loopback_dev':True,'chunk_bytes':262144,'sweep_interval_s':3600,
                'dashboard_dir':None,'unlock_shell_dir':None,'embedding':endpoint,
                'users':[{'id':'search-manager','type':'human','tokens':[{'id':'primary','hashFile':str(hashfile)}]}]}
            def eventually(client,mode):
                # Partial readiness is declared, not refused: an unpublished artifact is not ranked yet.
                deadline=time.monotonic()+25
                while time.monotonic()<deadline:
                    page=client.search('hayneedle',mode,visibility='external',kind='dir',created_by_user='search-manager')
                    if page['hits']:return page
                    time.sleep(.1)
                self.fail('publication did not complete before bounded deadline')
            server=None
            try:
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                client=ManureClient(server.api_url,token=token,cache_dir=str(root/'cache'))
                self.assertEqual(client.capabilities()['search_modes'],['lexical','semantic','hybrid'])
                self.assertEqual(model.snapshot(),[])
                payload=b'BINARY_SECRET_NOT_APPROVED_FOR_EMBEDDING\0'*9000
                sha=hashlib.sha256(payload).hexdigest()
                initialized=client.init_upload('metadata hayneedle','dir','external',[
                    {'kind':'file','path':'catalogue/hayneedle.bin','size':len(payload),'sha256':sha},{'kind':'dir','path':'empty'}],expires_in_s=60,
                    tags=['tagneedle','Release'],hostname='hostneedle',project_path='/projectneedle/path')
                aid=initialized['artifact_id'];password=initialized['external_password']
                for offset in range(0,len(payload),262144):client.put_chunk(aid,'catalogue/hayneedle.bin',offset,payload[offset:offset+262144])
                self.assertEqual(model.snapshot(),[],'ordinary upload called the model')
                start=time.monotonic();client.publish(aid)
                self.assertLess(time.monotonic()-start,2,'publish waited for external model IO')
                self.assertTrue(model.document_started.wait(timeout=5))
                # Query embedding is available while document work is incomplete:
                # the unpublished artifact is not ranked yet, never a lexical-mode fallback.
                waiting=client.search('hayneedle','semantic')
                self.assertEqual((waiting['hits'],waiting['pending']),([],1))
                start=time.monotonic();self.assertEqual(client.get_artifact(aid)['state'],'ready')
                self.assertLess(time.monotonic()-start,2,'model call held the authoritative transaction/root monitor')
                info=client.get_artifact(aid)
                self.assertEqual((info['tags'],info['hostname'],info['project_path']),
                    (['tagneedle','Release'],'hostneedle','/projectneedle/path'))
                for catalogue_text,retrieval_text,field in [('tagneedle','tagneedle','tag'),
                        ('hostneedle','hostneedle','hostname'),('projectneedle','/projectneedle/path','projectpath')]:
                    catalogue=client.list_artifacts(query=catalogue_text)
                    self.assertEqual([item['artifact_id'] for item in catalogue['artifacts']],[aid])
                    page=client.search(retrieval_text,'lexical')
                    self.assertEqual([item['artifact']['artifact_id'] for item in page['hits']],[aid])
                    self.assertIn(field,[e['field'] for e in page['hits'][0]['evidence']])
                lexical=client.search('hayneedle','lexical')
                self.assertEqual(lexical['count_scope'],'exactmatches');self.assertEqual(lexical['hits'][0]['embedding_space'],None)
                semantic=eventually(client,'semantic');hybrid=eventually(client,'hybrid')
                # MCP expressions use the actual typed client and owned provider;
                # rejected syntax must not reach either transport or model IO.
                from unittest.mock import patch
                from manure import mcp
                count=len(model.snapshot())
                with patch.object(mcp,'_client_from_env',return_value=client):
                    with patch.object(client,'_current',wraps=client._current) as current:
                        rejected=mcp.handle_tools_call('search',{'query':'mode:semantic unknown:private-secret'})
                        self.assertTrue(rejected['isError']);current.assert_not_called()
                    self.assertEqual(len(model.snapshot()),count)
                    self.assertNotIn('private-secret',json.dumps(rejected))
                    result=mcp.handle_tools_call('search',{'query':'mode:semantic access:external kind:dir owner:search-manager hayneedle','limit':5})
                    self.assertNotIn('isError',result,result)
                    page=json.loads(result['content'][0]['text'])
                    self.assertEqual(page['hits'][0]['artifact']['artifact_id'],aid)
                    # Without mode: text defaults to hybrid on a server that offers it.
                    defaulted=mcp.handle_tools_call('search',{'query':'access:external kind:dir hayneedle','limit':5})
                    self.assertNotIn('isError',defaulted,defaulted)
                    page=json.loads(defaulted['content'][0]['text'])
                    self.assertEqual((page['mode'],page['notice'],page['pending'],page['pending_note']),('hybrid',None,0,None))
                    self.assertEqual(page['hits'][0]['artifact']['artifact_id'],aid)
                hit=semantic['hits'][0]
                self.assertEqual(hit['artifact']['artifact_id'],aid)
                for key in ('embedding_profile','embedding_space','source_version'):self.assertRegex(hit[key],r'^[0-9a-f]{64}$')
                self.assertNotEqual(hit['embedding_profile'],hit['embedding_space'])
                self.assertEqual(hit['policy_id'],'manure-metadata-paths-v2');self.assertTrue(hit['generation_id'])
                self.assertEqual(hybrid['hits'][0]['embedding_space'],hit['embedding_space'])
                path_page=client.search('catalogue/hayneedle.bin','semantic')
                evidence_hits=semantic['hits']+path_page['hits']
                coordinates={(e['field'],e['text'],e['path']) for item in evidence_hits for e in item['evidence']}
                self.assertIn(('name','metadata hayneedle',None),coordinates)
                self.assertIn(('manifestpath','catalogue/hayneedle.bin','catalogue/hayneedle.bin'),coordinates)
                for item in evidence_hits:
                    self.assertEqual(item['source_version'],hit['source_version'])
                    self.assertEqual(item['generation_id'],hit['generation_id'])
                    self.assertEqual(item['embedding_space'],hit['embedding_space'])
                    for evidence in item['evidence']:
                        self.assertIn(evidence['field'],('name','manifestpath','tag','hostname','projectpath'));self.assertTrue(math.isfinite(evidence['score']))
                        if evidence['field']=='manifestpath':
                            self.assertIn(evidence['path'],('catalogue/hayneedle.bin','empty'));self.assertEqual(evidence['text'],evidence['path'])
                        else:
                            self.assertIsNone(evidence['path'])
                            expected={'name':['metadata hayneedle'],'tag':['tagneedle','Release'],
                                'hostname':['hostneedle'],'projectpath':['/projectneedle/path']}
                            self.assertIn(evidence['text'],expected[evidence['field']])
                for mode in ('lexical','semantic','hybrid'):
                    page=client.search('hayneedle',mode,tags=['Release','tagneedle'],hostname='hostneedle',project_path='/projectneedle/path')
                    self.assertEqual([item['artifact']['artifact_id'] for item in page['hits']],[aid])
                catalogue=client.list_artifacts(tags=['Release','tagneedle'],hostname='hostneedle',project_path='/projectneedle/path')
                self.assertEqual([item['artifact_id'] for item in catalogue['artifacts']],[aid])
                for filters in ({'visibility':'public'},{'kind':'file'},{'created_by_user':'not-the-creator'},
                        {'tags':['Release','missing']},{'tags':['release']},{'hostname':'HOSTNEEDLE'},
                        {'hostname':'hostnee'},{'project_path':'/Projectneedle/path'},{'project_path':'/projectneedle'}):
                    for mode in ('lexical','semantic','hybrid'):
                        self.assertEqual(client.search('hayneedle',mode,**filters)['hits'],[])
                    if 'kind' not in filters and 'created_by_user' not in filters:
                        self.assertEqual(client.list_artifacts(**filters)['artifacts'],[])
                encoded=json.dumps(model.snapshot(),ensure_ascii=False)
                documents='\n'.join(text for call in model.snapshot() for text in call['inputs'] if text.startswith('doc: '))
                for metadata in ('tagneedle','Release','hostneedle','/projectneedle/path'):
                    self.assertIn(metadata,documents)
                for secret in (token,password,sha,'BINARY_SECRET_NOT_APPROVED_FOR_EMBEDDING'):
                    self.assertNotIn(secret,encoded)
                self.assertTrue(all(call['authorization'] is None for call in model.snapshot()))
                # Unauthenticated management search must reject BEFORE model IO.
                count=len(model.snapshot());rid=uuid4();connection=http.client.HTTPConnection('127.0.0.1',server.bound_port,timeout=10)
                try:
                    command=cp.Command_Search(cp.SearchQuery('hayneedle',cp.SearchMode.Semantic,cp.SearchFilter(None,None,None,[],None,None),20,None))
                    connection.request('POST','/api/current',cp.encode_ueba(cp.ClientEnvelope(rid,cp.API_VERSION,command)),
                        {'Content-Type':cp.UEBA_MEDIA_TYPE,'Accept':cp.UEBA_MEDIA_TYPE})
                    response=connection.getresponse();self.assertEqual(response.status,401)
                    self.assertEqual(response.getheader('Content-Type'),cp.UEBA_MEDIA_TYPE)
                    refusal=cp.decode_ueba(cp.ServerEnvelope,response.read())
                    self.assertEqual(refusal.result.failure.code,cp.ErrorCode.Unauthorized)
                finally:connection.close()
                self.assertEqual(len(model.snapshot()),count)
                model.fail_all=True
                with self.assertRaises(ManureError) as outage:client.search('hayneedle','hybrid')
                self.assertEqual((outage.exception.code,outage.exception.message),('search-unavailable','query embedding failed'))
                self.assertEqual(client.search('hayneedle','lexical')['hits'][0]['artifact']['artifact_id'],aid)
                self.assertEqual(client.get_artifact(aid)['name'],'metadata hayneedle')
                server.close();server=None
                # Same dimensionality/URL is NOT profile or vector-space identity.
                model.fail_all=False;model.fail_documents=True
                config['embedding']=dict(endpoint,revision='immutable-v2')
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                client=ManureClient(server.api_url,token=token,cache_dir=str(root/'cache2'))
                incompatible=client.search('hayneedle','semantic')
                self.assertEqual((incompatible['hits'],incompatible['pending']),([],1),'publication of another profile was served')
                model.fail_documents=False
                replacement=eventually(client,'semantic')['hits'][0]
                self.assertNotEqual(replacement['embedding_profile'],hit['embedding_profile'])
                self.assertNotEqual(replacement['embedding_space'],hit['embedding_space'])
                self.assertNotEqual(replacement['generation_id'],hit['generation_id'])
                self.assertEqual(replacement['source_version'],hit['source_version'])
                # The API's minimum TTL is sixty seconds: store an expiry a few
                # seconds ahead through the owned database (row and retrieval
                # projection) so that one slow model call spans it.
                expires=int(time.time())+EXPIRY_LEAD_S
                database.set_artifact_expiry(aid,expires)
                model.query_started.clear();model.slow_query_once=5;delivered=[]
                def expiring_query():
                    try:delivered.append(client.search('hayneedle','semantic'))
                    except BaseException as error:delivered.append(type(error).__name__)
                query_thread=threading.Thread(target=expiring_query,daemon=True);query_thread.start()
                self.assertTrue(model.query_started.wait(timeout=5))
                self.assertLess(time.time(),expires,'fixture query did not start before the real expiry')
                query_thread.join(timeout=10);self.assertFalse(query_thread.is_alive())
                self.assertEqual(len(delivered),1);self.assertIsInstance(delivered[0],dict)
                self.assertEqual(delivered[0]['hits'],[],'stale pre-provider clock delivered expired metadata')
                self.assertEqual(client.search('hayneedle','lexical')['hits'],[])
                client.delete(aid)
                self.assertEqual(client.search('hayneedle','semantic')['hits'],[])
            finally:
                if server is not None:server.close()
                database.close();model.close()


    def test_reported_identity_is_adopted_held_while_the_service_reports_another_and_adopted_again_by_a_restart(self):
        with tempfile.TemporaryDirectory(prefix='manure-target-identity-') as tmp:
            root=Path(tmp);data=root/'data';data.mkdir(mode=0o700)
            token=A.generate_token();hashfile=root/'operator.digest';hashfile.write_text(A.sha256_hex(token)+'\n');hashfile.chmod(0o600)
            credential=root/'empty-model-credential';credential.write_text('');credential.chmod(0o600)
            model=ControlledEmbedding();model.slow_document_once=0;database=OwnedDatabase(tmp)
            first={'format':'embedding-manifest-v1','model':'fixture-model','revision':'reported-v1','dimensions':3,'sendDimensions':False,
                'queryPrefix':'query: ','documentPrefix':'doc: ','normalization':'cosine',
                'details':{'name':'Fixture model','weights':'0'*64,'runtime':'fixture runtime','dtype':'float32','pooling':'mean',
                    'maxInputTokens':512,'nativeDimensions':3,'matryoshka':[]}}
            second=dict(first,revision='reported-v2')
            model.manifest=first
            # The block of a reported identity: how the operation is reached and bounded, and where the manifest is.
            reported={'operationUrl':model.url,'manifestUrl':model.manifest_url,'credentialFile':str(credential),
                'deadlineMs':10000,'maxResponseBytes':65536,'maxBatch':8,'maxInputBytes':16384,'maxRequestBytes':65536,
                'maxConcurrent':2,'maxQueued':4,'batchSize':1,'leaseSeconds':3,'pollIntervalMs':500}
            config={'data_dir':str(data),'api_origin':'http://127.0.0.1:0','listen_address':'127.0.0.1','port':0,
                'content_mode':'path','content_suffix':'','loopback_dev':True,'chunk_bytes':262144,'sweep_interval_s':3600,
                'dashboard_dir':None,'unlock_shell_dir':None,'embedding':reported,
                'users':[{'id':'search-manager','type':'human','tokens':[{'id':'primary','hashFile':str(hashfile)}]}]}
            def eventually(client):
                deadline=time.monotonic()+25
                while time.monotonic()<deadline:
                    page=client.search('hayneedle','semantic')
                    if page['hits']:return page
                    time.sleep(.1)
                self.fail('publication did not complete before bounded deadline')
            def written(target,text):
                # The process's standard error, where the service writes the lines of its embedding identity.
                deadline=time.monotonic()+10
                while time.monotonic()<deadline:
                    if any(text in line for line in list(target._stderr)):return
                    time.sleep(.1)
                self.fail('the service did not write: '+text)
            server=None
            try:
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                client=ManureClient(server.api_url,token=token,cache_dir=str(root/'cache'))
                self.assertEqual(client.capabilities()['search_modes'],['lexical','semantic','hybrid'])
                written(server,f'manure embedding manifest adopted id={space_id(first)} model="fixture-model" revision="reported-v1" dimensions=3 replaced=none')
                aid=client.init_upload('identity hayneedle','dir','internal',[{'kind':'dir','path':'empty'}])['artifact_id']
                client.publish(aid)
                hit=eventually(client)['hits'][0]
                self.assertEqual((hit['artifact']['artifact_id'],hit['embedding_space']),(aid,space_id(first)))
                # The service starts to serve another model: its answers carry another stamp and none is accepted.
                model.manifest=second
                with self.assertRaises(ManureError) as held:client.search('hayneedle','semantic')
                self.assertEqual((held.exception.code,held.exception.message),('search-unavailable','query embedding failed'))
                written(server,f'manure embedding service reports another manifest bound={space_id(first)} reported={space_id(second)}')
                self.assertEqual(client.search('hayneedle','lexical')['hits'][0]['artifact']['artifact_id'],aid)
                server.close();server=None
                # A restart adopts what the service reports, and what the index holds is embedded again.
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                client=ManureClient(server.api_url,token=token,cache_dir=str(root/'cache2'))
                written(server,f'manure embedding manifest adopted id={space_id(second)} model="fixture-model" revision="reported-v2" dimensions=3 replaced={space_id(first)}')
                written(server,'manure embedding manifest replaced: what the index holds under the earlier embedding space is embedded again')
                replacement=eventually(client)['hits'][0]
                self.assertEqual((replacement['artifact']['artifact_id'],replacement['embedding_space']),(aid,space_id(second)))
                self.assertNotEqual(replacement['generation_id'],hit['generation_id'])
                self.assertEqual(replacement['source_version'],hit['source_version'])
            finally:
                if server is not None:server.close()
                database.close();model.close()

    def test_dashboard_retrieval_real_browser_controlled_provider_and_no_provider(self):
        with tempfile.TemporaryDirectory(prefix='manure-dashboard-retrieval-') as tmp:
            root=Path(tmp);data=root/'data';data.mkdir(mode=0o700)
            identity=bf._make_identity(tmp);token=identity.token;hashfile=Path(identity.hash_file)
            credential=root/'empty-model-credential';credential.write_text('');credential.chmod(0o600)
            model=ControlledEmbedding();model.slow_document_once=0
            database=OwnedDatabase(tmp)
            endpoint={'operationUrl':model.url,'model':'fixture-model','revision':'immutable-browser-v1','dimensions':3,'sendDimensions':True,
                'documentPrefix':'doc: ','queryPrefix':'query: ','normalization':'cosine','credentialFile':str(credential),
                'deadlineMs':10000,'maxResponseBytes':65536,'maxBatch':8,'maxInputBytes':16384,'maxRequestBytes':65536,
                'maxConcurrent':2,'maxQueued':4,'batchSize':1,'leaseSeconds':3,'pollIntervalMs':500}
            config={'data_dir':str(data),'api_origin':'http://127.0.0.1:0','listen_address':'127.0.0.1','port':0,
                'content_mode':'path','content_suffix':'','loopback_dev':True,'chunk_bytes':262144,'sweep_interval_s':3600,
                'dashboard_dir':str(Path(__file__).resolve().parents[1]/'web/dashboard'),'unlock_shell_dir':None,'embedding':endpoint,
                'users':[{'id':'search-manager','type':'human','enabled':True,'login':identity.login,
                    'passwordHashFile':identity.password_hash_file,'tokens':[{'id':'primary','hashFile':str(hashfile)}]}]}
            server=None
            def browser(stage):
                payload={'base':server.api_url,'token':token,'login':identity.login,'loginPassword':identity.password,
                    'stage':stage,'browser':os.environ['MANURE_CHROMIUM_BIN'],
                    'core':os.environ['MANURE_PLAYWRIGHT_CORE_PATH'],'artifacts':os.environ.get('MANURE_UX_ARTIFACTS','')}
                result=subprocess.run([os.environ.get('MANURE_NODE_BIN','node'),str(Path(__file__).resolve().parent/'browser/dashboard-retrieval.mjs')],
                    input=json.dumps(payload).encode(),capture_output=True,timeout=120)
                self.assertEqual(result.returncode,0,result.stderr.decode()[-2000:])
                return json.loads(result.stdout)
            try:
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                client=ManureClient(server.api_url,token=token,cache_dir=str(root/'cache'))
                payload=b'BINARY_SECRET_NOT_APPROVED_FOR_EMBEDDING\x00'*100
                sha=hashlib.sha256(payload).hexdigest()
                initialized=client.init_upload('<img src=x onerror=alert(1)> hayneedle','dir','external',
                    [{'kind':'file','path':'catalogue/hayneedle.bin','size':len(payload),'sha256':sha}])
                aid=initialized['artifact_id']
                client.put_chunk(aid,'catalogue/hayneedle.bin',0,payload);client.publish(aid)
                deadline=time.monotonic()+25
                while time.monotonic()<deadline:
                    try:
                        if client.search('hayneedle','semantic')['hits']:break
                    except ManureError as error:self.assertEqual(error.code,'search-unavailable')
                    time.sleep(.1)
                else:self.fail('controlled provider publication exceeded 25 seconds')
                before=len(model.snapshot())
                self.assertEqual(browser('lexical')['requests'].count('Lexical'),1)
                self.assertEqual(len(model.snapshot()),before,'lexical browser request called embedding provider')
                semantic=browser('semantic')
                self.assertEqual(semantic['requests'].count('Semantic'),1)
                self.assertEqual(semantic['requests'].count('Hybrid'),2,'explicit submit and recovered Enter after canceled pointer only')
                calls=model.snapshot()[before:]
                self.assertGreaterEqual(len(calls),2)
                self.assertTrue(all('BINARY_SECRET_NOT_APPROVED_FOR_EMBEDDING' not in str(call) for call in calls))
                model.fail_all=True
                previous=len(model.snapshot())
                outage=browser('outage')
                # Explicit hybrid (refused), explicit lexical, then search text: hybrid re-run once lexically.
                self.assertEqual(outage['requests'].count('Hybrid'),2)
                self.assertEqual(outage['requests'].count('Lexical'),2)
                self.assertEqual(len(model.snapshot()),previous+2,'outage fallback or lexical requested an embedding')
                model.fail_all=False
                # An artifact whose document embedding keeps failing stays unindexed: pending for semantic search.
                model.fail_documents=True
                payload=b'unindexed'
                pending=client.init_upload('unindexed-item','file','internal',
                    [{'kind':'file','path':'unindexed.txt','size':len(payload),'sha256':hashlib.sha256(payload).hexdigest()}])
                client.put_chunk(pending['artifact_id'],'unindexed.txt',0,payload);client.publish(pending['artifact_id'])
                self.assertEqual(browser('pending')['requests'].count('Hybrid'),2)
                server.close();server=None
                model.fail_documents=False
                previous=len(model.snapshot())
                config['embedding']=None
                server=TargetServer(config,tmp,owned_database=database,close_database=False)
                self.assertEqual(browser('no-provider')['requests'].count('Lexical'),2)
                self.assertEqual(len(model.snapshot()),previous,'no-provider browser caused model request')
            finally:
                if server is not None:server.close()
                database.close();model.close()


if __name__=='__main__':unittest.main()
