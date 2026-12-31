"""Manual controlled stores/transports. No SQL engine, provider or native process."""
import ast
from email.message import Message
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
import uuid
from ingest_ueba import IngestCodecs
from workflow_v3 import BoundFile, WorkflowManifest, IngestLimits, IngestReceipt, FINGERPRINT_TABLES, canonical


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def legacy_fingerprint_tables():
    """The tables that run_real.fingerprint declares, read from the function's own declaration (its local `tables`):
    for each label the table and the columns of its order."""
    tree = ast.parse((Path(__file__).resolve().parents[1] / 'run_real.py').read_text())
    function = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'fingerprint')
    return ast.literal_eval(next(node for node in function.body if isinstance(node, ast.Assign)
                                 and any(isinstance(target, ast.Name) and target.id == 'tables' for target in node.targets)).value)


def bound_file(root, name, value):
    path = root / name; raw = json.dumps(value, ensure_ascii=False).encode(); path.write_bytes(raw)
    return BoundFile(path, sha(raw))


def fixture():
    return {'fixtureId':'workflow-synthetic','factFormat':'ordered-string-values-v1','factNormalization':'casefold-and-collapse-whitespace-only',
      'fixedQueryPolicy':'lexical-curated-keywords-semantic-hybrid-natural-question-v1',
      'documents':[{'id':'a','principal':'reader','title':'Synthetic ledger','expectedProblem':['fact'],'expectedContext':['bootstrap'],
        'messages':[{'id':'bootstrap','role':'system','text':'Context-only setup instruction.'},
          {'id':'fact','role':'assistant','text':'Approved port 4319. '+ 'ledger detail. '*1200 + '\x00😀'}]},
        {'id':'b','principal':'restricted','title':'Private synthetic','expectedProblem':['seal'],'expectedContext':[],
         'messages':[{'id':'seal','role':'user','text':'Seal OPAL.'}]}],
      'tasks':[{'id':'q','principal':'reader','split':'holdout','question':'Which approved port?', 'query':'Which approved port?',
        'facts':{'values':['4319']},'factAliases':[[]],'relevant':['a'],
        'evidence':[{'document':'a','messageId':'fact','quote':'Approved port 4319.'}],
        'fixedQueries':{'lexical':'approved port','semantic':'Which approved port?','hybrid':'Which approved port?'}}]}


SOURCE_POLICY_IDENTITY = 'source-policy'


def current_model_catalog(embedding, annotation, source_policy):
    """The ch_embedding_spaces / ch_index_profiles rows the current server registers, from the documented tuple shapes
    (Retrieval.scala EmbeddingSpace.json and IndexProfiles.scala); the endpoint is not part of either identity."""
    request_policy = {'strict-json-schema':'strict-json-schema:responseTokens2048',
                      'glm-max-reasoning':'glm-max-reasoning:responseTokens65536'}[annotation['requestPolicy']]
    space_desc = ['embedding-space-v2',embedding['model'],embedding['revision'],embedding['dimensions'],embedding['sendDimensions'],
                  embedding['queryPrefix'],embedding['documentPrefix'],'cosine']
    space = sha(json.dumps(space_desc,separators=(',',':')).encode())
    profile_desc = ['index-profile-descriptor-v2',[annotation['model'],annotation['revision'],request_policy,str(annotation['maxResponseBytes'])],source_policy]
    profile = sha(json.dumps(['context-aware-problems-profile-v2',space,profile_desc],separators=(',',':')).encode())
    return {'spaces':[{'id':space,'descriptor':space_desc}],
            'profiles':[{'profile':profile,'embedding_space':space,'policy':'ContextAwareProblemsV1','descriptor':profile_desc}]}


class Case:
    def __init__(self, root):
        self.root = root; self.fixture = fixture(); fixture_binding = bound_file(root,'fixture.json',self.fixture)
        self.rubric = {'policy':'evidence-assessment-v3','fixtureSha256':fixture_binding.sha256,'tasks':{'q':{'principal':'reader','propositions':[
          {'id':'port','valueIndex':0,'anchorsAny':[{'document':'a','messageId':'fact','start':14,'end':18}],
           'qualifiersAll':[{'document':'a','messageId':'fact','start':0,'end':19}], 'factualCriteria':'4319 is approved port.'}]}}}
        embedding = {'endpoint':'http://127.0.0.1:9/embed','model':'embedding','revision':'pinned','dimensions':2,'sendDimensions':True,'queryPrefix':'','documentPrefix':''}
        annotation = {'requestPolicy':'strict-json-schema','endpoint':'http://127.0.0.1:9/annotate','model':'annotation','revision':'pinned','maxResponseBytes':65536}
        models = current_model_catalog(embedding,annotation,SOURCE_POLICY_IDENTITY)
        self.space = models['spaces'][0]['id']; self.profile = models['profiles'][0]['profile']
        catalog = bound_file(root,'models.json',models)
        tokens = {}; ingest_tokens = {}; static = []
        for principal in ('reader','restricted'):
            for scope, store in [('Read',tokens),('Ingest',ingest_tokens)]:
                path = root/(principal+'-'+scope); path.write_text('synthetic-'+principal+'-'+scope); path.chmod(0o600); store[principal] = str(path)
                static.append({'id':str(uuid.uuid5(uuid.NAMESPACE_URL,principal+scope)),'userId':principal,'tokenFile':str(path),'scopes':[scope]})
        self.config = {'allowedOrigin':'http://127.0.0.1:12345','maxBodyBytes':8388608,'maxFileBytes':4194304,'maxFiles':1,'maxMessages':10000,
          'staticTokens':static,'users':[{'id':p,'enabled':True} for p in ('reader','restricted')],'embedding':embedding,'annotation':annotation}
        config = bound_file(root,'config.json',self.config)
        self.owned = {'origin':'http://127.0.0.1:12345','pid':123,'executable':'/not-executed','elfSha256':'a'*64,'runId':'synthetic-run',
          'profileSha256':'b'*64,'modelCatalogSha256':catalog.sha256,'tokenFiles':tokens,'ingestTokenFiles':ingest_tokens}
        owned = bound_file(root,'owned.json',self.owned)
        self.manifest = WorkflowManifest(owned,config,catalog,fixture_binding)
        self.limits = IngestLimits.from_config(self.config)
        self.receipts = {d['id']:{'requestId':str(uuid.uuid5(uuid.NAMESPACE_URL,'req/'+d['id'])),
          'sessionId':str(uuid.uuid5(uuid.NAMESPACE_URL,'sid/'+d['id'])),'revision':1,'jobId':str(uuid.uuid5(uuid.NAMESPACE_URL,'job/'+d['id']))} for d in self.fixture['documents']}
        self.generations = {d['id']:str(uuid.uuid5(uuid.NAMESPACE_URL,'gen/'+d['id'])) for d in self.fixture['documents']}

    def output(self, name):
        result = self.root/name; result.mkdir(mode=0o700); return result


def ingest_codecs():
    root = Path(__file__).resolve().parents[1]
    return IngestCodecs(Path(shutil.which('node')).resolve(), root, root.parents[1])


class MemoryIngest:
    def __init__(self):
        self.codecs = ingest_codecs()
        self.requests = []; self.sources = set()

    def submit(self, prepared):
        value = self.codecs.decode('IngestRequest', prepared.body); key = (prepared.principal,value['source']['producerSessionId'])
        if key in self.sources:
            raise ValueError('no automatic revision retry')
        self.sources.add(key); self.requests.append(prepared)
        receipt = {'requestId':prepared.request_id,'sessionId':str(uuid.uuid5(uuid.NAMESPACE_URL,'ingested/'+key[1])),
                   'revision':1,'jobId':str(uuid.uuid5(uuid.NAMESPACE_URL,'ingested-job/'+key[1]))}
        return IngestReceipt.parse_wire(self.codecs.encode('IngestReceipt', receipt), prepared.request_id, self.codecs)


class MemoryResponse:
    def __init__(self, raw, media):
        self.raw = raw; self.status = 200; self.headers = Message()
        for value in media: self.headers['Content-Type'] = value
    def __enter__(self): return self
    def __exit__(self, *args): return False
    def read(self, maximum): return self.raw[:maximum]


class MemoryOpener:
    def __init__(self):
        self.requests = []; self.raw_reply = None
        self.media = ['application/x-baboon-ueba']
        self.codecs = ingest_codecs()
    def open(self, request, timeout):
        if request.full_url != 'http://127.0.0.1:12345/api/ingest' or request.method != 'POST':
            raise AssertionError('unbounded route')
        if any(request.get_header(header) != 'application/x-baboon-ueba' for header in ['Accept', 'Content-type']):
            raise AssertionError('missing UEBA ingest negotiation')
        self.requests.append((request.full_url,request.data,timeout))
        value = self.codecs.decode('IngestRequest', request.data)
        raw = self.raw_reply if self.raw_reply is not None else self.codecs.encode('IngestReceipt', {'requestId':value['requestId'],
          'sessionId':str(uuid.uuid5(uuid.NAMESPACE_URL,'http-session')),'revision':1,'jobId':str(uuid.uuid5(uuid.NAMESPACE_URL,'http-job'))})
        self.last_raw = raw
        return MemoryResponse(raw, self.media)


class MemoryPublication:
    def __init__(self, case):
        self.case = case; self.queries = []; self.messages = {}; self.spans = {}; self.metadata = {}; self.pieces = []
        for doc in case.fixture['documents']:
            did = doc['id']; sid = case.receipts[did]['sessionId']; rows = []; spans = []
            for pos,m in enumerate(doc['messages']):
                text = m['text'].replace(chr(0),'\\u0000'); raw = text.encode()
                rows.append({'messageId':m['id'],'valueId':m['id'],'position':pos,'recordIndex':pos,'role':m['role'],'bytes':len(raw),'sha256':sha(raw)})
                if m['id'] in doc['expectedContext']:
                    spans.append({'kind':'context','messageId':m['id'],'messagePosition':pos,'start':0,'end':len(raw)})
                else:
                    spans.append({'kind':'problem','messageId':m['id'],'messagePosition':pos,'start':0,'end':len(raw)})
                    count = 1001 if doc['principal']=='reader' else 1
                    chars = list(text); base,extra = divmod(len(chars),count); start = 0; char_start = 0
                    for n in range(count):
                        char_end = char_start + base + (n<extra); part = ''.join(chars[char_start:char_end]); end = start+len(part.encode())
                        piece = {'document':did,'sessionId':sid,'messageId':m['id'],'position':pos,'start':start,'end':end,'text':part,
                                 'vector':[1.0,float(n%3+1)],'owner':doc['principal'],'badLink':False}
                        self.pieces.append(piece)
                        for kind in ('chunk','search'): spans.append({'kind':kind,'messageId':m['id'],'messagePosition':pos,'start':start,'end':end})
                        char_start = char_end; start = end
            self.messages[sid] = rows; self.spans[sid] = spans
            count = sum(p['sessionId']==sid for p in self.pieces); receipt=case.receipts[did]
            run = str(uuid.uuid5(uuid.NAMESPACE_URL,'run/'+did))
            self.metadata[sid] = {'sessionId':sid,'owner':doc['principal'],'revision':1,'generationId':case.generations[did],'publishedRevision':1,
              'retired':False,'tombstone':False,'profile':case.profile,'format':'ContextAwareProblems','project':'relevance-synthetic-run',
              'source':{'collectorNamespace':'context-eval-v3','discoveryRootId':'synthetic','format':'Pi','producerSessionId':'synthetic-run-'+did,'subagentId':None},
              'messageCount':len(rows),'ownerEnabled':True,'ownerTarget':case.profile,'jobId':receipt['jobId'],'jobState':'Complete','jobRevision':1,
              'jobProfile':case.profile,'runId':run,'generationRunId':run,'completedWindows':1,'totalWindows':1,'receiptMatches':True,
              'chunkCount':count,'searchCount':count,'pieceCount':count}

    def __call__(self, statement):
        self.queries.append(statement)
        if 'workflow-v3:candidates' in statement:
            pieces = [p for p in self.pieces if p['owner']=='reader']; eligible = [p for p in pieces if len(p['vector'])==2]
            result = {'poolPieces':len(pieces),'eligiblePieces':len(eligible),'badDimensions':sum(len(p['vector'])!=2 for p in pieces),
              'badVectors':sum(not all(math.isfinite(v) for v in p['vector']) or not any(p['vector']) for p in pieces),
              'badLinks':sum(p['badLink'] for p in pieces),'distinctVectors':len({tuple(p['vector']) for p in eligible}),
              'sessions':len({p['sessionId'] for p in eligible})}
        else:
            match = re_query(statement)
            kind,sid=match
            if sid not in self.metadata: raise AssertionError('unknown publication source')
            if kind=='publication': result=self.metadata[sid]
            elif kind=='source': result=self.messages[sid]
            elif kind=='spans': result=self.spans[sid]
            elif kind=='checkpoints': result=[{'stage':'Annotation','parts':1,'windows':1,'first':0,'last':0}]
            else: raise AssertionError('unsupported read statement')
        return json.dumps(result)


def re_query(statement):
    import re
    match=re.search(r'workflow-v3:(publication|source|spans|checkpoints):([0-9a-f-]+)',statement)
    if match is None: raise AssertionError('non-allowlisted SQL statement')
    return match.groups()


class MemoryReadBridge:
    def __init__(self, case, publication):
        self.case=case; self.publication=publication; self.calls=[]; self.events=[]
        self.identities={p:{'id':p,'scopes':['Read']} for p in ('reader','restricted')}
    def call(self,name,arguments,principal):
        self.calls.append((name,dict(arguments),principal))
        if name=='whoami': return {'user':self.identities[principal]}
        if name=='get_chunks':
            sid=arguments['sessionId']; meta=self.publication.metadata[sid]
            piece=next(p for p in self.publication.pieces if p['sessionId']==sid)
            chunk={'id':str(uuid.uuid5(uuid.NAMESPACE_URL,'chunk/'+sid)),'sessionId':sid,'text':piece['text'],'summary':'annotation, not source','tags':[],
                   'spans':[{'messageId':piece['messageId'],'start':piece['start'],'end':piece['end']}],'score':0}
            result={'view':{'revision':1,'generationId':meta['generationId']},'offset':0,'total':meta['pieceCount'],'chunks':[chunk]}
        elif name=='search_sessions': result={'hits':[],'total':0,'countScope':'ExactMatches','rankingLimit':None}
        else: raise AssertionError('forbidden whole message/session/provider call')
        self.events.append({'taskId':'trusted-preflight','tool':name,'arguments':arguments,'result':result})
        return result


class MemoryFingerprint:
    def __init__(self): self.rows={t.label:[] for t in FINGERPRINT_TABLES}; self.statements=[]
    def __call__(self,statement):
        if 'workflow-v3:fingerprint' not in statement: raise AssertionError('unexpected SQL')
        self.statements.append(statement); tables={}
        for table in FINGERPRINT_TABLES:
            rows=self.rows[table.label]
            ordered=sorted(rows,key=lambda row:tuple(row[k] for k in table.order.split(',')))
            # What the statement asks of this table's rows: the members that it leaves out of a row's hashed text.
            asked=statement[statement.index(f"'{table.label}',("):]; asked=asked[:asked.index(f'FROM {table.table}) t)')]
            left_out=re.findall(r"FROM json_each\(row_to_json\(t\)\) WITH ORDINALITY m WHERE m\.key<>'(\w+)'\)",asked)
            hashes=[]
            for row in ordered:
                projected=row if table.columns=='*' else {k:row[k] for k in table.columns.split(',')}
                projected={k:v for k,v in projected.items() if k not in left_out}
                hashes.append(sha(json.dumps(projected,separators=(',',':')).encode()))
            tables[table.label]={'table':table.table,'count':len(ordered),'sha256':sha(''.join(hashes).encode())}
        return json.dumps(tables)
