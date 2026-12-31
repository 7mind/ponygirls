"""Specified BG/Effectual-Group current transport, real client filesystem algorithms.

A typed controlled transport is not a legacy Python HTTP server or PostgreSQL
oracle. Real replacement executable/browser/native acceptance is separate.
"""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from urllib.parse import parse_qs, unquote, urlsplit
from uuid import UUID

from current_fixture import ueba_reply
from manure import current_protocol as p
from manure.client import ManureClient, ManureError

TOKEN='A'*43
PASSWORD='B'*42+'A'
AID='a'*32
ORIGIN='http://127.0.0.1:47329'
CONTENT='http://'+AID+'.artifacts.localhost:47329'
CHUNK=262144


class CurrentTransport:
    def __init__(self, content_base=CONTENT):
        self.requests=[];self.commands=[];self.files=[];self.received={};self.state=p.ArtifactState.Uploading
        self.visibility=p.Visibility.Internal;self.content_base=content_base;self.name='fixture'
        self.tags=[];self.hostname=None;self.project_path=None
        self.override=None
        # Advertised search modes, the Search page, and per-mode Search failures (code, message).
        self.search_modes=list(p.SearchMode);self.search_page=p.SearchPage([],0,p.SearchCountScope.ExactMatches,None,None,0)
        self.search_failures={}

    def artifact(self):
        return p.Artifact(AID,self.name,p.ArtifactKind.Directory,self.visibility,self.state,'u',
            '2026-11-03T00:00:00Z',None,sum(f.size for f in self.files if isinstance(f,p.ManifestEntry_File)),
            sum(isinstance(f,p.ManifestEntry_File) for f in self.files),self.content_base,self.tags,self.hostname,self.project_path)

    def request(self,method,url,headers,body):
        self.requests.append((method,url,dict(headers),body));path=urlsplit(url).path
        if method in ('POST', 'PUT'):
            assert headers.get('Accept') == p.UEBA_MEDIA_TYPE
            assert headers.get('Content-Type') == (p.UEBA_MEDIA_TYPE if method == 'POST' else 'application/octet-stream')
        if self.override is not None:
            result=self.override(method,url,headers,body)
            if result is not None:return result
        if method=='POST' and path.endswith('/__manure/current'):
            self.assert_content(headers)
            req=p.decode_ueba(p.ContentEnvelope,body);command=req.command;extra={}
            if isinstance(command,p.ContentCommand_Unlock):
                assert command.password==PASSWORD
                assert headers['Origin']==ORIGIN if self.content_base.startswith(ORIGIN) else headers['Origin']==CONTENT
                extra={'Set-Cookie':'mgrant-dev=grant-cookie; Path=/; HttpOnly; SameSite=Lax'}
                result=p.Result_Ok()
            elif isinstance(command,p.ContentCommand_GetManifest):
                if self.visibility is not p.Visibility.Public:assert headers.get('Cookie')=='mgrant-dev=grant-cookie'
                result=p.Result_ArtifactManifest(p.Manifest(AID,self.state,self.files))
            else:result=p.Result_Ok()
            return ueba_reply(200,p.ServerEnvelope(req.requestId,result),extra)
        if method=='POST' and path=='/api/current':
            req=p.decode_ueba(p.ClientEnvelope,body);assert req.apiVersion==p.API_VERSION
            command=req.command;self.commands.append(command)
            assert headers.get('Authorization')=='Bearer '+TOKEN
            assert 'Cookie' not in headers
            if isinstance(command,p.Command_InitUpload):
                self.files=command.files;self.name=command.name;self.visibility=command.visibility
                self.tags=command.tags;self.hostname=command.hostname;self.project_path=command.projectPath
                result=p.Result_UploadInitialized(AID,CHUNK,self.content_base,PASSWORD if command.visibility is p.Visibility.External else None)
            elif isinstance(command,p.Command_GetArtifact):result=p.Result_ArtifactInfo(self.artifact())
            elif isinstance(command,p.Command_GetManifest):result=p.Result_ArtifactManifest(p.Manifest(AID,self.state,self.files))
            elif isinstance(command,p.Command_GetUploadStatus):
                progress=[]
                for f in self.files:
                    if isinstance(f,p.ManifestEntry_File):
                        data=self.received.get(f.path,b'');progress.append(p.FileProgress(f.path,f.size,len(data),[p.ByteRange(0,len(data))] if data else []))
                result=p.Result_UploadProgress(p.UploadStatus(AID,self.state,CHUNK,progress))
            elif isinstance(command,p.Command_FinishUpload):
                for f in self.files:
                    if isinstance(f,p.ManifestEntry_File):assert hashlib.sha256(self.received.get(f.path,b'')).hexdigest()==f.sha256
                self.state=p.ArtifactState.Ready;result=p.Result_UploadFinished(AID,self.state,self.content_base)
            elif isinstance(command,p.Command_PatchArtifact):
                if command.patch.name is not None:self.name=command.patch.name
                if command.patch.visibility is not None:self.visibility=command.patch.visibility
                result=p.Result_ArtifactPatched(self.artifact(),PASSWORD if self.visibility is p.Visibility.External else None)
            elif isinstance(command,p.Command_ListArtifacts):result=p.Result_Catalogue(p.CataloguePage([self.artifact()],None))
            elif isinstance(command,p.Command_Whoami):result=p.Result_Identity(p.Principal('u','t',p.PrincipalType.Agent))
            elif isinstance(command,p.Command_RotateExternalPassword):result=p.Result_PasswordRotated(PASSWORD)
            elif isinstance(command,p.Command_CreateGrant):result=p.Result_GrantCreated('handoff',60)
            elif isinstance(command,p.Command_GetCapabilities):
                result=p.Result_CapabilityInfo(p.Capabilities(p.ContentMode.Path,self.search_modes,True,CHUNK,200,
                    4*CHUNK,2**29,2**31,10000,31536000,'fixture'))
            elif isinstance(command,p.Command_Search) and command.query.mode in self.search_failures:
                code,message=self.search_failures[command.query.mode]
                return ueba_reply(503,p.ServerEnvelope(req.requestId,p.Result_Error(p.Failure(code,message,None))))
            elif isinstance(command,p.Command_Search):result=p.Result_SearchResults(self.search_page)
            else:result=p.Result_Ok()
            return ueba_reply(200,p.ServerEnvelope(req.requestId,result))
        if method=='PUT' and path==f'/api/current/artifacts/{AID}/chunks':
            assert headers['Authorization']=='Bearer '+TOKEN
            q=parse_qs(urlsplit(url).query);name=q['path'][0];offset=int(q['offset'][0])
            assert hashlib.sha256(body).hexdigest()==headers['X-Chunk-Sha256']
            data=self.received.get(name,b'')
            if offset < len(data):assert data[offset:offset+len(body)]==body
            else:assert offset==len(data);self.received[name]=data+body
            return ueba_reply(200,p.ChunkReceipt(name,offset,len(body),len(self.received[name])))
        if method=='GET' and path.endswith('/content'):
            if '/__manure/files/' in path:self.assert_content(headers);enc=path.split('/__manure/files/')[1][:-8]
            else:
                assert headers['Authorization']=='Bearer '+TOKEN
                assert path.startswith(f'/api/current/artifacts/{AID}/files/')
                enc=path.split('/files/')[1][:-8]
            data=self.received[unquote(enc)]
            if 'Range' not in headers:return 200,{},data
            start,end=map(int,headers['Range'][6:].split('-'));end=min(end,len(data)-1)
            return 206,{'Content-Range':f'bytes {start}-{end}/{len(data)}'},data[start:end+1]
        raise AssertionError((method,path))

    @staticmethod
    def assert_content(headers):
        assert not any(k.lower()=='authorization' for k in headers)


class CurrentClientTests(unittest.TestCase):
    def test_full_upload_fetch_empty_dirs_hashes_ranges_and_secret_free_cache(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);src=root/'source';src.mkdir();(src/'empty').mkdir()
            data=b'hello\x00current'*200000;(src/'é.bin').write_bytes(data)
            transport=CurrentTransport();client=ManureClient(ORIGIN,TOKEN,cache_dir=root/'cache',transport=transport)
            result=client.upload_path(src,'external')
            self.assertEqual(result['external_password'],PASSWORD)
            self.assertEqual(result['access'],'external')
            self.assertEqual(list((root/'cache/uploads').glob('*.json')),[])
            client.fetch_to_dest(AID,root/'dest')
            self.assertEqual((root/'dest/é.bin').read_bytes(),data)
            self.assertTrue((root/'dest/empty').is_dir())
            self.assertTrue(any(m=='PUT' for m,*_ in transport.requests))
            self.assertTrue(any(method=='GET' and 'Range' in headers for method,_,headers,_ in transport.requests),
                            'fixture must exercise actual bounded range download, not a bare GET')
            self.assertTrue(all('/api/v1' not in url for _,url,_,_ in transport.requests))

    def test_restart_resume_uses_committed_ranges_without_restart_or_secret_cache(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);src=root/'source.bin';src.write_bytes(b'x'*(CHUNK+41));transport=CurrentTransport()
            count=0
            def interrupt(method,url,headers,body):
                nonlocal count
                if method=='PUT':
                    count+=1
                    if count==2:raise OSError('canary-network-detail')
            transport.override=interrupt
            client=ManureClient(ORIGIN,TOKEN,cache_dir=root/'cache',transport=transport)
            with self.assertRaises(ManureError) as error:client.upload_path(src,'external')
            self.assertNotIn('canary',str(error.exception))
            cache=(root/'cache/uploads'/f'{AID}.json').read_text()
            self.assertNotIn(TOKEN,cache);self.assertNotIn(PASSWORD,cache)
            transport.override=None;transport.requests=[]
            restarted=ManureClient(ORIGIN,TOKEN,cache_dir=root/'cache',transport=transport)
            result=restarted.upload_path(src,'external',resume_id=AID)
            puts=[r for r in transport.requests if r[0]=='PUT']
            self.assertEqual(len(puts),1);self.assertIn('offset='+str(CHUNK),puts[0][1])
            self.assertIsNone(result['external_password']);self.assertIn('rotate-password',result['password_note'])
            self.assertEqual(list((root/'cache/uploads').glob('*.json')),[])

    def test_typed_catalogue_patch_management_and_search(self):
        transport=CurrentTransport();client=ManureClient(ORIGIN,TOKEN,transport=transport)
        self.assertEqual(client.whoami(),{'user_id':'u','token_id':'t','type':'agent'})
        page=client.list_artifacts(query='Straße',sort_by='name',direction='asc')
        self.assertEqual(page['artifacts'][0]['artifact_id'],AID)
        command=transport.commands[-1]
        self.assertIsInstance(command,p.Command_ListArtifacts);self.assertEqual(command.query.query,'Straße')
        for kwargs,kind in [({},p.ExpiryChange_Keep),({'expires_in_s':None},p.ExpiryChange_Clear),({'expires_in_s':60},p.ExpiryChange_Set)]:
            client.patch_artifact(AID,**kwargs);self.assertIsInstance(transport.commands[-1].patch.expiry,kind)
        self.assertEqual(client.search('content','hybrid')['count_scope'],'exactmatches')
        self.assertIs(transport.commands[-1].query.mode,p.SearchMode.Hybrid)
        self.assertEqual(client.create_grant(AID)['expires_in_s'],60)
        self.assertEqual(client.rotate_password(AID)['external_password'],PASSWORD)
        self.assertEqual(client.delete(AID),{'ok':True})

    def test_content_external_token_free_and_path_grant_scope(self):
        for content in [CONTENT,ORIGIN+'/view/'+AID]:
            with self.subTest(content=content),tempfile.TemporaryDirectory() as tmp:
                transport=CurrentTransport(content);transport.state=p.ArtifactState.Ready;transport.visibility=p.Visibility.External
                transport.files=[p.ManifestEntry_File('f',4,hashlib.sha256(b'data').hexdigest()),p.ManifestEntry_Directory('empty')]
                transport.received={'f':b'data'}
                client=ManureClient(ORIGIN,TOKEN,transport=transport)
                client.fetch_to_dest(content,Path(tmp)/'dest',password=PASSWORD)
                self.assertEqual((Path(tmp)/'dest/f').read_bytes(),b'data')
                for method,url,headers,body in transport.requests:
                    self.assertNotIn('Authorization',headers)
                    self.assertNotIn(PASSWORD,url)
                    if body:
                        env=p.decode_ueba(p.ContentEnvelope,body)
                        self.assertIsInstance(env.command,(p.ContentCommand_Unlock,p.ContentCommand_GetManifest))
                self.assertEqual(len(client._grants),1)

    def test_untrusted_current_faults_and_protocol_shapes_do_not_echo_secrets(self):
        for status,payload in [(200,b'{"requestId":"bad","result":{"Ok":{}}}'),
                               (200,b'{"result":{"Ok":{}},"result":{"Ok":{}}}'),
                               (503,b'canary-'+TOKEN.encode())]:
            with self.subTest(status=status):
                transport=CurrentTransport();transport.override=lambda *_:(status,{'Content-Type':p.UEBA_MEDIA_TYPE},payload)
                client=ManureClient(ORIGIN,TOKEN,transport=transport)
                with self.assertRaises(ManureError) as error:client.whoami()
                self.assertNotIn(TOKEN,str(error.exception));self.assertNotIn('canary',str(error.exception))

    def test_only_one_complete_ueba_reply_is_accepted_for_commands_receipts_and_errors(self):
        transport = CurrentTransport()
        client = ManureClient(ORIGIN, TOKEN, transport=transport)
        for status in (200, 409):
            for headers, encode in [({}, p.encode_ueba), ({'Content-Type': 'application/json'}, p.encode_ueba),
                                    ({'Content-Type': p.UEBA_MEDIA_TYPE + '; charset=utf-8'}, p.encode_ueba),
                                    ({'Content-Type': p.UEBA_MEDIA_TYPE}, p.dumps),
                                    ({'Content-Type': p.UEBA_MEDIA_TYPE}, lambda v: p.encode_ueba(v) + b'!')]:
                def reply(method, url, _, body):
                    request_id = p.decode_ueba(p.ClientEnvelope, body).requestId if method == 'POST' else UUID(int=0)
                    if status == 409:
                        message = p.ServerEnvelope(request_id, p.Result_Error(p.Failure(p.ErrorCode.ChunkConflict, TOKEN, None)))
                    elif method == 'POST':
                        message = p.ServerEnvelope(request_id, p.Result_Identity(p.Principal('u', 't', p.PrincipalType.Human)))
                    else:
                        message = p.ChunkReceipt('f', 0, 1, 1)
                    return status, headers, encode(message)
                transport.override = reply
                for call in (client.whoami, lambda: client.put_chunk(AID, 'f', 0, b'x')):
                    with self.subTest(headers=headers, status=status, call=call.__name__):
                        with self.assertRaises(ManureError) as error:
                            call()
                        self.assertEqual(error.exception.code, 'bad-envelope' if status == 200 else 'unavailable')
                        self.assertNotIn(TOKEN, str(error.exception))

    def test_unauthenticated_chunk_failure_and_error_correlation(self):
        transport = CurrentTransport()
        client = ManureClient(ORIGIN, TOKEN, transport=transport)
        for request_id, expected in [(UUID(int=0), 'unauthorized'), (UUID(int=1), 'unavailable')]:
            refusal = p.ServerEnvelope(request_id, p.Result_Error(p.Failure(p.ErrorCode.Unauthorized, TOKEN, None)))
            transport.override = lambda *_: ueba_reply(401, refusal)
            for call in (client.whoami, lambda: client.put_chunk(AID, 'f', 0, b'x')):
                with self.assertRaises(ManureError) as error:
                    call()
                self.assertEqual((error.exception.code, error.exception.http_status), (expected, 401))

    def test_domain_error_retry_after_and_chunk_receipt_mismatch(self):
        transport=CurrentTransport()
        def fail(method,url,headers,body):
            if method=='POST':
                req=p.decode_ueba(p.ClientEnvelope,body)
                return ueba_reply(429,p.ServerEnvelope(req.requestId,p.Result_Error(p.Failure(p.ErrorCode.RateLimited,TOKEN,7))),{'Retry-After':'7'})
            return ueba_reply(200,p.ChunkReceipt('other',0,1,1))
        transport.override=fail;client=ManureClient(ORIGIN,TOKEN,transport=transport)
        with self.assertRaises(ManureError) as error:client.whoami()
        self.assertEqual(error.exception.code,'rate-limited');self.assertEqual(error.exception.retry_after,'7')
        self.assertNotIn(TOKEN,str(error.exception))
        with self.assertRaises(ManureError) as error:client.put_chunk(AID,'f',0,b'x')
        self.assertEqual(error.exception.code,'bad-envelope')


if __name__=='__main__':unittest.main()
