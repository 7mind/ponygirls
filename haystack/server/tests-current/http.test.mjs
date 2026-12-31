import {describe,it,before,after} from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import net from 'node:net';
import {randomUUID} from 'node:crypto';
import path from 'node:path';
import {writeFile} from 'node:fs/promises';
import {fixture,api,encode,decode,binary,fromBinary,UEBA_MEDIA_TYPE,document,rid,sleep,ReloadProbeRoute} from './fixture.mjs';

describe('current Scala HTTP/auth/domain',()=>{
 let f;before(async()=>{f=await fixture();});after(async()=>{await f?.stop();});
 const fault=async(response,status,code)=>{assert.equal(response.status,status);assert.equal(response.headers.get('cache-control'),'no-store');const body=decode(api.Failure,await response.json());assert.equal(body.code,code);return body;};
 const login=async()=>{const r=await f.login();const value=await r.json();assert.deepEqual([value.user.id,value.user.login,value.user.displayName],['alice','alice','Alice']);assert.match(value.user.actor,/^[0-9a-f]{64}$/u);return r.headers.get('set-cookie');};
 const get=(key,revision)=>f.call('/api/v1/get',encode(api.GetRequest,new api.GetRequest(key,revision)),{token:f.tokens.alice});
 const Newest=new api.SearchSort('modified-at','desc');
 const find=(server,credentials,query,limit,cursor,sort,preferRelevance,evidence)=>server.call('/api/v1/find',encode(api.FindRequest,new api.FindRequest(query,limit,cursor,sort,preferRelevance,evidence)),credentials);
 const found=async response=>{assert.equal(response.status,200);return decode(api.FindResult,await response.json());};
 // The contributions of ranks 1 to 3, and the sum of two of rank 1 (a match by words counts as rank 1).
 const Rank1='0.016393442622950819672131147541';const Rank2='0.016129032258064516129032258065';const Rank3='0.015873015873015873015873015873';const TwiceRank1='0.032786885245901639344262295082';
 const NotConfigured='semantic retrieval is not configured; lexical-only capability';const EmbeddingFailed='query embedding failed';
 // How long the indexing worker has to publish a case's records after their commits.
 const PublicationMs=5000;
 it('exact bearer, missing/wrong credentials, ambiguous cookie+bearer, no-store errors',async()=>{
  for(const authorization of [undefined,'Bearer nope','bearer '+f.tokens.alice,'Bearer  '+f.tokens.alice,'Bearer '+f.tokens.alice+' x'])await fault(await f.call('/api/v1/get',new Uint8Array(),authorization?{headers:{Authorization:authorization}}:{}),401,'unauthorized');
  const cookie=(await login()).split(';')[0];
  await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice,headers:{Cookie:cookie}}),401,'ambiguous-credentials');
  await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',headers:{Cookie:cookie+'; '+cookie}}),401,'ambiguous-credentials');
 });
 it('current version info and explicit removed/future version rejection',async()=>{
  const versions=await f.call('/api/versions',undefined,{method:'GET'});assert.equal(decode(api.VersionInfo,await versions.json()).current,'1.0.0');
  for(const version of ['0.9.0','9.0.0'])await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice,headers:{'X-Haystack-Version':version}}),400,'version-mismatch');
 });
 it('old media and malformed writes cannot commit, even if a legacy client offers a valid operation',async()=>{
  const key='http:wire';const id=rid();const value=new api.PutRequest(key,new api.DocumentPayload(document()),0,id);
  const legacy=JSON.stringify(encode(api.PutRequest,value));const bytes=binary(api.PutRequest,value);
  const authorization={Authorization:'Bearer '+f.tokens.bot};
  for(const [path,options,status] of [
   ['/api/versions',{},406],
   ['/api/v1/put',{method:'POST',headers:{...authorization,'Content-Type':'application/json'},body:legacy},406],
   ['/api/v1/put',{method:'POST',headers:{...authorization,Accept:UEBA_MEDIA_TYPE,'Content-Type':'application/json'},body:legacy},415],
   ['/api/v1/put',{method:'POST',headers:{...authorization,Accept:UEBA_MEDIA_TYPE,'Content-Type':UEBA_MEDIA_TYPE+'; charset=utf-8'},body:bytes},415]
  ]){
   const response=await fetch(f.base+path,options);
   assert.equal(response.status,status);assert.equal(response.headers.get('cache-control'),'no-store');assert.equal((await response.arrayBuffer()).byteLength,0);
  }
  for(const malformed of [Buffer.from(legacy),bytes.slice(0,-1),Buffer.concat([bytes,bytes])])await fault(await f.call('/api/v1/put',malformed,{token:f.tokens.bot}),400,'bad-envelope');
  await fault(await get(key),404,'not-found');
  const committed=await f.call('/api/v1/put',bytes,{token:f.tokens.bot});
  assert.equal(committed.status,200);assert.equal(committed.headers.get('content-type'),UEBA_MEDIA_TYPE);
  const receipt=fromBinary(api.PutResult,new Uint8Array(await committed.arrayBuffer()));
  assert.deepEqual([receipt.key,receipt.revision,receipt.replayed],[key,1,false]);
 });
 it('login ignores stale cookies; rolling cookie flags/restart persistence/logout',async()=>{
  const response=await f.login({Cookie:'haystack-dev=stale'});assert.equal(response.status,200);
  const cookie=response.headers.get('set-cookie');for(const flag of ['haystack-dev=','HttpOnly','Path=/','SameSite=Strict','Max-Age=34560000'])assert.ok(cookie.includes(flag));assert.ok(!cookie.includes('Secure'));
  const pair=cookie.split(';')[0];await f.restart();
  const who=await f.call('/api/v1/whoami',undefined,{method:'GET',headers:{Cookie:pair}});assert.equal(who.status,200);assert.ok(who.headers.get('set-cookie').includes('Max-Age=34560000'));
  const identity=decode(api.Identity,await who.json());assert.deepEqual([identity.userId,identity.userType,identity.activityProjectId],['alice','human','agent-activity']);assert.notEqual(identity.tokenId,'browser');
  const logout=await f.call('/api/v1/logout',undefined,{headers:{Cookie:pair,Origin:f.base}});assert.equal(logout.status,200);assert.ok(logout.headers.get('set-cookie').includes('Max-Age=0'));
  // Copied session cookies fail after logout, but the declarative bearer remains valid.
  await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',headers:{Cookie:pair}}),401,'unauthorized');
  assert.equal((await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice})).status,200);
 });
 it('Host and Origin validation, cookie CSRF, bearer without browser Origin',async()=>{
  const cookie=(await login()).split(';')[0];
  await fault(await f.call('/api/v1/put',new Uint8Array(),{headers:{Cookie:cookie}}),403,'forbidden');
  await fault(await f.call('/api/v1/login',encode(api.LoginRequest,new api.LoginRequest(f.tokens.alice)),{headers:{Origin:'http://evil.test'}}),403,'forbidden');
  await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice,headers:{Origin:'http://evil.test'}}),403,'forbidden');
  await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice,headers:{Host:'evil.test'}}),403,'forbidden');
  assert.equal((await f.put('http:csrf')).status,200);
  const cookieWrite=await f.call('/api/v1/put',encode(api.PutRequest,new api.PutRequest('http:cookie',new api.DocumentPayload(document()),0,rid())),{headers:{Cookie:cookie,Origin:f.base}});assert.equal(cookieWrite.status,200);
 });
 it('full lossless document, Unicode/prototype keys/numbers, tags/links order, both identities stamp history',async()=>{
  const doc='{"title":"café 🐎","description":"d","fields":{"__proto__":{"constructor":9007199254740993},"n":0.10,"e":1e2,"z":-0,"a":[null,true,"𝄞"]},"type":"fact","status":"actual","importance":"low","human-attention":"required","links":[["rel","http:absent"],["rel","http:absent"]],"tags":["b","a","b"]}';
  const key='p%3Ax:caf%C3%A9%20%F0%9F%90%8E';const id=rid();
  const first=decode(api.PutResult,await (await f.put(key,doc,0,id)).json());assert.equal(first.revision,1);assert.equal(first.metadata.modifiedBy,'bot');
  const current=decode(api.Item,await (await get(key)).json());for(const raw of ['9007199254740993','0.10','1e2','-0','"__proto__"','🐎'])assert.ok(current.document.json.includes(raw));
  assert.equal(current.metadata.createdAt,first.metadata.createdAt,'PG and receipt timestamp agree exactly');
  const replay=decode(api.PutResult,await (await f.put(key,doc,0,id)).json());assert.equal(replay.replayed,true);assert.deepEqual(replay.metadata,first.metadata);
  assert.equal((await f.put(key,doc.replace('café','human edit'),1,rid(),f.tokens.alice)).status,200);
  const old=decode(api.Item,await (await get(key,1)).json());assert.equal(old.document.json,current.document.json);assert.equal(old.metadata.createdBy,'bot');
  const now=decode(api.Item,await (await get(key)).json());assert.equal(now.metadata.modifiedBy,'alice');assert.equal(now.metadata.createdBy,'bot');
  const history=await f.call('/api/v1/history',encode(api.HistoryRequest,new api.HistoryRequest(key)),{token:f.tokens.bot});const h=decode(api.HistoryResult,await history.json());assert.deepEqual(h.revisions.map(x=>[x.revision,x.modifiedBy,x.tokenId]),[[2,'alice','browser'],[1,'bot','default']]);
  // The same actual executable must preserve old accepted static labels, not
  // Java's broader whitespace classification or a reattributed replay scope.
  const users=f.config.auth.users;const legacyUser='legacy\u001cwriter';const legacyToken='legacy\u001ftoken';const legacyKey='http:legacy-identity';const legacyId=rid();
  try{
   await f.reload(auth=>{auth.users=users.map(user=>user.id==='alice'?{...user,id:legacyUser,tokens:user.tokens.map(token=>({...token,id:legacyToken}))}:user);});
   const who=await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice});assert.equal(who.status,200);const identity=decode(api.Identity,await who.json());assert.deepEqual([identity.userId,identity.tokenId],[legacyUser,legacyToken]);
   const acknowledged=await f.put(legacyKey,document(),0,legacyId,f.tokens.alice);assert.equal(acknowledged.status,200);assert.equal(decode(api.PutResult,await acknowledged.json()).metadata.createdBy,legacyUser);
   const retry=await f.put(legacyKey,document(),0,legacyId,f.tokens.alice);assert.equal(retry.status,200);assert.equal(decode(api.PutResult,await retry.json()).replayed,true);
   const saved=await f.call('/api/v1/history',encode(api.HistoryRequest,new api.HistoryRequest(legacyKey)),{token:f.tokens.bot});const revisions=decode(api.HistoryResult,await saved.json()).revisions;assert.deepEqual(revisions.map(value=>[value.modifiedBy,value.tokenId]),[[legacyUser,legacyToken]]);
  }finally{await f.reload(auth=>{auth.users=users;});}
 });
 it('CAS, terminal replay persistence, no ID mutation, UUIDv7 envelope, duplicate-key errors',async()=>{
  const key='http:cas';const doc=document();const id=rid();assert.equal((await f.put(key,doc,0,id)).status,200);
  await fault(await f.put(key,document({title:'changed'}),0,id),409,'replay-conflict');
  const failed=rid();const first=await fault(await f.put(key,doc,0,failed),409,'conflict');
  assert.equal((await f.put(key,document({title:'next'}),1)).status,200);
  const again=await fault(await f.put(key,doc,0,failed),409,'conflict');assert.equal(again.currentRevision,first.currentRevision);
  const invalidId=rid();await fault(await f.put('http:invalid','{}',0,invalidId),400,'invalid-document');await fault(await f.put('http:invalid',doc,0,invalidId),409,'replay-conflict');
  const syntaxId=rid();await fault(await f.put('http:syntax','{"title":"a","title":"b"}',0,syntaxId),400,'bad-envelope');assert.equal((await f.put('http:syntax',doc,0,syntaxId)).status,200);
  await fault(await f.put('http:uuid4',doc,0,'0193e8d5-6f5c-4a1b-8c2d-000000000001'),400,'bad-envelope');
  await fault(await f.put('a:b:c',doc),400,'invalid-id');await fault(await f.put('http:missing',doc,1),404,'not-found');
 });
 it('concurrent same-ID commits produce one durable revision and stable replay outcomes',async()=>{
  const id=rid();const responses=await Promise.all(Array.from({length:16},()=>f.put('http:concurrent',document(),0,id)));for(const r of responses)assert.equal(r.status,200);
  const results=await Promise.all(responses.map(r=>r.json()));assert.equal(results.filter(r=>!r.replayed).length,1);assert.ok(results.every(r=>r.revision===1));
  const h=await f.call('/api/v1/history',encode(api.HistoryRequest,new api.HistoryRequest('http:concurrent')),{token:f.tokens.alice});assert.equal(decode(api.HistoryResult,await h.json()).revisions.length,1);
 });
 it('global complete-set sorting, scope-bound saved cursor, live archive semantics',async()=>{
  for(const [id,title] of [['a','zebra'],['b','alpha'],['c','middle']])assert.equal((await f.put('sort:'+id,document({title}))).status,200);
  const search=async(query,project,limit,cursor,sort=new api.SearchSort('title','asc'))=>f.call('/api/v1/search',encode(api.SearchRequest,new api.SearchRequest(query,project,limit,cursor,sort)),{token:f.tokens.alice});
  const page=decode(api.SearchResult,await(await search('','sort',1)).json());assert.equal(page.items[0].title,'alpha');assert.ok(page.cursor);
  const next=decode(api.SearchResult,await(await search('','sort',1,page.cursor)).json());assert.equal(next.items[0].title,'middle');
  await fault(await search('','sort',2,page.cursor),400,'invalid-cursor');await fault(await search('','http',1,page.cursor),400,'invalid-cursor');
  await f.put('sort:b',document({title:'alpha',status:'archived'}),1);const defaultPage=decode(api.SearchResult,await(await search('','sort',10)).json());assert.equal(defaultPage.items.length,2);const archivePage=decode(api.SearchResult,await(await search('archived:all','sort',10)).json());assert.equal(archivePage.items.length,3);
 });
 it('analyze UTF16 spans, parser-backed completion, observed values and invalid input',async()=>{
  const analyze=await f.call('/api/v1/query/analyze',encode(api.QueryRequest,new api.QueryRequest('"🐎 alpha" AND unknown:x',24)),{token:f.tokens.bot});const value=decode(api.AnalyzeResult,await analyze.json());assert.equal(value.valid,false);assert.equal(value.spans[0].start,15);assert.equal(value.spans[0].end,24);
  const complete=await f.call('/api/v1/complete',encode(api.QueryRequest,new api.QueryRequest('sta',3)),{token:f.tokens.bot});assert.ok(decode(api.CompletionResult,await complete.json()).suggestions.includes('status:'));
  await fault(await f.call('/api/v1/complete',encode(api.QueryRequest,new api.QueryRequest('sta'+' '.repeat(4094),3)),{token:f.tokens.bot}),400,'invalid-query');
  await fault(await f.call('/api/v1/complete',encode(api.QueryRequest,new api.QueryRequest('a😀b',2)),{token:f.tokens.bot}),400,'bad-envelope');
  const zero='created-at >= "0000-01-01T00:00:00Z"';const zeroAnalyze=await f.call('/api/v1/query/analyze',encode(api.QueryRequest,new api.QueryRequest(zero,zero.length)),{token:f.tokens.bot});assert.equal(decode(api.AnalyzeResult,await zeroAnalyze.json()).valid,false);
  await fault(await f.call('/api/v1/search',encode(api.SearchRequest,new api.SearchRequest(zero,undefined,20,undefined,new api.SearchSort('key','asc'))),{token:f.tokens.bot}),400,'invalid-query');
  for(let batch=0;batch<2;batch++){const tags=Array.from({length:60},(_,index)=>'aa'+String(batch*60+index).padStart(3,'0'));if(batch===1)tags.push('zzneedle');assert.equal((await f.put('completion:dense-'+batch,document({tags}))).status,200);}
  for(const fragment of ['tag:zz','tags:zz','TAG:ZZ']){const suggestions=await f.call('/api/v1/complete',encode(api.QueryRequest,new api.QueryRequest(fragment,fragment.length)),{token:f.tokens.bot});assert.equal(suggestions.status,200);assert.ok(decode(api.CompletionResult,await suggestions.json()).suggestions.includes(fragment.slice(0,fragment.indexOf(':'))+':zzneedle'),'eligible prefix must be selected before100 earlier tags');}
  const values=await f.call('/api/v1/values',encode(api.ValuesRequest,new api.ValuesRequest('type')),{token:f.tokens.bot});assert.ok(decode(api.ValuesResult,await values.json()).values.includes('fact'));
  await fault(await f.call('/api/v1/values',encode(api.ValuesRequest,new api.ValuesRequest('bad')),{token:f.tokens.bot}),404,'not-found');
  await fault(await f.call('/api/v1/get',Buffer.from('{"key":"a:b","key":"c:d","revision":null}'),{token:f.tokens.bot}),400,'bad-envelope');
  await fault(await f.call('/api/v1/search',{query:'',project:null,limit:1,cursor:null,sort:{field:'evil',direction:'asc'}},{token:f.tokens.bot}),400,'bad-envelope');
 });
 it('explicit metadata lexical retrieval, pointer provenance, archived/scope filters, semantic unavailable',async()=>{
  await f.put('retrieve:one',document({title:'distinctive zebra',fields:{visible:'quartz retrieval fixture',n:12}}));
  await f.put('retrieve:archived',document({title:'distinctive zebra',status:'archived'}));
  const search=mode=>f.call('/api/v1/retrieve',encode(api.RetrieveRequest,new api.RetrieveRequest('quartz',mode,'retrieve',false,0,10)),{token:f.tokens.alice});
  const response=await search(api.RetrievalMode.Lexical);assert.equal(response.status,200);const result=decode(api.RetrieveResult,await response.json());assert.equal(result.sources.length,1);assert.equal(result.sources[0].pointer,'/visible');assert.equal(result.sources[0].key,'retrieve:one');assert.equal(result.countScope,'ExactMatches');
  for(const mode of [api.RetrievalMode.Semantic,api.RetrievalMode.Hybrid])await fault(await search(mode),503,'unavailable');
 });
 it('find and find-analyze on a lexical-only server: a column page and its cursor, a defaulted lexical answer with scores, evidence and its reason, a directive served or refused, and log rows of both routes',async()=>{
  const session={headers:{Cookie:(await login()).split(';')[0]}};
  const tokenId=decode(api.Identity,await(await f.call('/api/v1/whoami',undefined,{method:'GET',...session})).json()).tokenId;
  for(const [id,over] of [['a',{title:'alpha gantry',description:'The gantry crane lifts.'}],['b',{title:'bravo'}],['c',{title:'charlie',tags:['gantry']}]])assert.equal((await f.put('find:'+id,document(over))).status,200);
  const byTitle=new api.SearchSort('title','asc');
  // No search text: no mode, the column order although relevance is preferred, and a cursor that search's is not.
  const first=await found(await find(f,session,'project:find',2,undefined,byTitle,true,false));
  assert.deepEqual(first.records.map(record=>[record.summary.key,record.score,record.description,record.evidence]),[['find:a',undefined,undefined,[]],['find:b',undefined,undefined,[]]]);
  assert.deepEqual([first.mode,first.defaulted,first.fallbackReason,first.relevanceOrdered,first.total,first.nearestPerText,first.pending],[undefined,false,undefined,false,undefined,undefined,0n]);
  const rest=await found(await find(f,session,'project:find',2,first.cursor,byTitle,true,false));assert.deepEqual([rest.records.map(record=>record.summary.key),rest.cursor],[['find:c'],undefined]);
  const searched=await f.call('/api/v1/search',encode(api.SearchRequest,new api.SearchRequest('project:find',undefined,2,undefined,byTitle)),{token:f.tokens.bot});
  await fault(await find(f,session,'project:find',2,decode(api.SearchResult,await searched.json()).cursor,byTitle,true,false),400,'invalid-cursor');
  // Search text without a directive where the server offers no hybrid: lexical, declared with its reason.
  const text=await found(await find(f,session,'project:find (gantry OR crane)',20,undefined,Newest,true,true));
  assert.deepEqual([text.mode,text.defaulted,text.fallbackReason,text.relevanceOrdered,text.total,text.nearestPerText,text.pending,text.cursor],[api.RetrievalMode.Lexical,true,NotConfigured,true,2n,undefined,0n,undefined]);
  assert.deepEqual(text.records.map(record=>[record.summary.key,record.summary.revision,record.score,record.description,record.evidence]),[
   ['find:a',1,TwiceRank1,new api.FindDescription('The gantry crane lifts.',false),[new api.FindEvidence(api.FindEvidenceKind.Words,'title','/title',1,'alpha gantry',false,false,[new api.FindMark(6,12)])]],
   ['find:c',1,Rank1,new api.FindDescription('d',false),[new api.FindEvidence(api.FindEvidenceKind.Words,'tags','/tags/0',1,'gantry',false,false,[new api.FindMark(0,6)])]]]);
  const directed=await found(await find(f,session,'project:find MODE:Lexical gantry',20,undefined,Newest,true,false));
  assert.deepEqual([directed.mode,directed.defaulted,directed.fallbackReason,directed.total],[api.RetrievalMode.Lexical,false,undefined,2n]);
  for(const mode of ['semantic','hybrid'])assert.equal((await fault(await find(f,session,`mode:${mode} project:find gantry`,20,undefined,Newest,true,false),503,'unavailable')).message,NotConfigured);
  assert.deepEqual((await fault(await find(f,session,'gantry mode:fast',20,undefined,Newest,true,false),400,'invalid-query')).spans,[new api.Span('mode must be lexical, semantic, or hybrid',12,16)]);
  await fault(await find(f,session,'gantry',0,undefined,Newest,true,false),400,'bad-envelope');
  const analyze=async query=>{const response=await f.call('/api/v1/find-analyze',encode(api.QueryRequest,new api.QueryRequest(query,0)),session);assert.equal(response.status,200);return decode(api.AnalyzeResult,await response.json());};
  assert.deepEqual(await analyze('project:find gantry MODE:Hybrid'),new api.AnalyzeResult(true,[]));
  assert.deepEqual(await analyze('NOT mode:lexical gantry'),new api.AnalyzeResult(false,[new api.Span('mode directive must be at the top level of the query',4,16)]));
  // Only this session's rows carry its token label; the process output arrives apart from the responses.
  const expected=[['whoami',200],['find',200],['find',200],['find',400],['find',200],['find',200],['find',503],['find',503],['find',400],['find',400],['find-analyze',200],['find-analyze',200]];
  const rows=()=>f.logs().filter(row=>row.tokenId===tokenId).map(row=>[row.route,row.status]);
  for(const end=Date.now()+1000;rows().length<expected.length&&Date.now()<end;)await sleep(10);
  assert.deepEqual(rows(),expected);
 });
 it('find with a controlled embedding provider: a semantic directive in the order of the nearest set, a hybrid answer by words and by meaning with every member and its relevance cursor, and an outage as the declared fallback or the refusal',async()=>{
  let outage=false;const quay=[Math.cos(0.3),Math.sin(0.3)];
  const provider=http.createServer(async(request,response)=>{const body=[];for await(const chunk of request)body.push(chunk);
   if(outage){response.writeHead(503);response.end('{}');return;}
   const data=JSON.parse(Buffer.concat(body).toString()).input.map((text,index)=>({index,embedding:text.includes('harbour')?[1,0]:text.includes('quay')?quay:[0,1]}));response.setHeader('Content-Type','application/json');response.end(JSON.stringify({data}));
  });
  await new Promise(resolve=>provider.listen(0,'127.0.0.1',resolve));let g;
  try{
   g=await fixture({},async(config,{dir})=>{
    const credential=path.join(dir,'model-key');await writeFile(credential,'',{mode:0o600});
    Object.assign(config.retrieval,{maxChunkBytes:4096,embedding:{operationUrl:`http://127.0.0.1:${provider.address().port}/embeddings`,model:'controlled-fixture',revision:'immutable-fixture-v1',dimensions:2,sendDimensions:true,documentPrefix:'DOC:',queryPrefix:'QUERY:',normalization:'cosine',credentialFile:credential,deadlineMs:5000,maxResponseBytes:65536,maxBatch:4,maxInputBytes:8192,maxRequestBytes:65536}});
   });
   const bot={token:g.tokens.bot};
   // By the provider's vectors the titles are the first, second and third nearest to the query "harbour"; only the first holds the word.
   const One=['near:one','harbour pilot'];const Two=['near:two','quay notes'];const Three=['near:three','lighthouse keeper'];
   for(const [key,title] of [One,Two,Three])assert.equal((await g.put(key,document({title}))).status,200);
   const scored=result=>result.records.map(record=>[record.summary.key,record.summary.title,record.score]);
   const said=result=>[result.mode,result.defaulted,result.fallbackReason,result.relevanceOrdered,result.total,result.nearestPerText,result.pending];
   let semantic;for(const end=Date.now()+PublicationMs;Date.now()<end;){semantic=await found(await find(g,bot,'mode:semantic harbour',20,undefined,Newest,true,false));if(semantic.pending===0n&&semantic.records.length===3)break;await sleep(50);}
   assert.deepEqual([scored(semantic),said(semantic),semantic.cursor],[[[...One,Rank1],[...Two,Rank2],[...Three,Rank3]],[api.RetrievalMode.Semantic,false,undefined,true,3n,100,0n],undefined]);
   const title=(kind,text,marks)=>new api.FindEvidence(kind,'title','/title',1,text,false,false,marks);
   const hybrid=await found(await find(g,bot,'harbour',2,undefined,Newest,true,true));
   assert.deepEqual(hybrid.records.map(record=>[record.summary.key,record.summary.title,record.score,record.description,record.evidence]),[
    [...One,TwiceRank1,new api.FindDescription('d',false),[title(api.FindEvidenceKind.Words,'harbour pilot',[new api.FindMark(0,7)]),title(api.FindEvidenceKind.Meaning,'harbour pilot',[])]],
    [...Two,Rank2,new api.FindDescription('d',false),[title(api.FindEvidenceKind.Meaning,'quay notes',[])]]]);
   assert.deepEqual(said(hybrid),[api.RetrievalMode.Hybrid,true,undefined,true,3n,100,0n]);
   const next=await found(await find(g,bot,'harbour',2,hybrid.cursor,Newest,true,true));
   assert.deepEqual([scored(next),said(next),next.cursor],[[[...Three,Rank3]],[api.RetrievalMode.Hybrid,true,undefined,true,3n,100,0n],undefined]);
   outage=true;
   const fallback=await found(await find(g,bot,'harbour',2,undefined,Newest,true,false));
   assert.deepEqual([scored(fallback),said(fallback)],[[[...One,Rank1]],[api.RetrievalMode.Lexical,true,EmbeddingFailed,true,1n,undefined,0n]]);
   assert.equal((await fault(await find(g,bot,'mode:hybrid harbour',2,undefined,Newest,true,false),503,'unavailable')).message,EmbeddingFailed);
   assert.equal((await fault(await find(g,bot,'harbour',2,hybrid.cursor,Newest,true,true),503,'unavailable')).message,EmbeddingFailed);
  }finally{await g?.stop();await new Promise(resolve=>provider.close(resolve));}
 });
 it('dynamic successes/faults are no-store/no-referrer and oversized envelopes fail closed',async()=>{
  for(const response of [await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.bot}),await f.call('/api/v1/does-not-exist',undefined,{token:f.tokens.bot})]){assert.equal(response.headers.get('cache-control'),'no-store');assert.equal(response.headers.get('referrer-policy'),'no-referrer');}
  await fault(await f.call('/api/v1/get',Buffer.alloc(3*1024*1024+1),{token:f.tokens.bot}),413,'too-large');
 });
 // The server's limit of a request body, and how much of a refused body it reads at the most before it answers.
 const BodyLimit=3*1024*1024;const RefusedBodyBound=4*BodyLimit;
 // An answer to a request whose body the server does not read comes in milliseconds; one that waited for the body
 // would come when the body's 30 seconds are over.
 const AtOnceMs=10000;
 // Repetitions observe a rate; they are not retries, and every one must pass. A server that answers before it has
 // read the body fails a repetition with a declared length practically always, one without about every second time.
 const RefusedBodyRepetitions=5;
 // A body the server refuses on a real connection. The suite's fetch reports the server's reset only when it loses a
 // race, so these cases use a socket and say what its client saw.
 const request=(path,presented,framing,body)=>Buffer.concat([Buffer.from(`POST ${path} HTTP/1.1\r\nHost: 127.0.0.1:${f.port}\r\nAccept: ${UEBA_MEDIA_TYPE}\r\nContent-Type: ${UEBA_MEDIA_TYPE}\r\nX-Haystack-Version: 1.0.0\r\n${presented}\r\n${framing}\r\n\r\n`),body]);
 const post=(framing,body)=>request('/api/v1/get',`Authorization: Bearer ${f.tokens.bot}`,framing,body);
 const answerIn=bytes=>{
  const end=bytes.indexOf('\r\n\r\n');if(end<0)return undefined;
  const head=bytes.subarray(0,end).toString('latin1');const length=Number(/^content-length: (\d+)$/imu.exec(head)[1]);
  assert.equal(/^content-type: (.+)$/imu.exec(head)[1],UEBA_MEDIA_TYPE);
  return bytes.length<end+4+length?undefined:[Number(head.split(' ',2)[1]),fromBinary(api.Failure,bytes.subarray(end+4,end+4+length)).code];
 };
 // One request on a connection of its own, `message` in one write. The client ends its side when the answer is
 // complete. What it saw until the connection closed: whether the write was taken, the answer and after how long,
 // an error of the socket, and whether the server ended its side (a reset does not).
 const exchanged=message=>new Promise(resolve=>{
  const seen={written:undefined,answer:undefined,answeredAfterMs:undefined,error:undefined,endedByServer:false};let received=Buffer.alloc(0);const started=performance.now();
  const socket=net.connect(f.port,'127.0.0.1',()=>socket.write(message,error=>{seen.written=error?error.code:'all';}));
  socket.on('data',chunk=>{received=Buffer.concat([received,chunk]);if(seen.answer)return;seen.answer=answerIn(received);if(seen.answer){seen.answeredAfterMs=performance.now()-started;socket.end();}});
  socket.on('end',()=>{seen.endedByServer=true;});socket.on('error',error=>{seen.error=error.code;});socket.on('close',()=>resolve(seen));
 });
 const TooLarge=[413,'too-large'];
 it('a refused body within the bound is read to its end: its sender writes all of it, reads too-large and is not reset, with a declared length and without',async()=>{
  // The largest such body. Declared, it is far more than the socket buffers take from a sender whose peer does not read.
  const spaces=Buffer.alloc(RefusedBodyBound,0x20);const piece=64*1024;
  const chunked=Buffer.concat(Array.from({length:RefusedBodyBound/piece},(_,index)=>[Buffer.from(piece.toString(16)+'\r\n'),spaces.subarray(index*piece,(index+1)*piece),Buffer.from('\r\n')]).flat().concat(Buffer.from('0\r\n\r\n')));
  for(const [framing,message] of [['declared',post(`Content-Length: ${RefusedBodyBound}`,spaces)],['chunked',post('Transfer-Encoding: chunked',chunked)]])for(let repetition=1;repetition<=RefusedBodyRepetitions;repetition++){
   const {answeredAfterMs,...seen}=await exchanged(message);
   assert.deepEqual([framing,repetition,seen],[framing,repetition,{written:'all',answer:TooLarge,error:undefined,endedByServer:true}]);
  }
 });
 it('a declared length beyond the bound, one beyond the limit of a sender that expects 100 Continue, and one beyond the limit of a login, which no identity precedes, are refused at once: the answer does not wait for the body',async()=>{
  const login=request('/api/v1/login',`Origin: ${f.base}`,`Content-Length: ${BodyLimit+1}`,Buffer.alloc(0));
  for(const message of [post(`Content-Length: ${RefusedBodyBound+1}`,Buffer.alloc(1024,0x20)),post(`Content-Length: ${BodyLimit+1}\r\nExpect: 100-Continue`,Buffer.alloc(0)),login]){
   const seen=await exchanged(message);
   assert.deepEqual(seen.answer,TooLarge);assert.ok(seen.answeredAfterMs<AtOnceMs,`answered after ${seen.answeredAfterMs} ms`);
  }
 });
 it('configured principal rate admission rejects overflow without changing identities',async()=>{
  const limited=await fixture({rateLimit:{windowMs:60000,max:1}});try{
   assert.equal((await limited.call('/api/v1/whoami',undefined,{method:'GET',token:limited.tokens.bot})).status,200);
   const denied=await limited.call('/api/v1/whoami',undefined,{method:'GET',token:limited.tokens.bot});assert.equal(denied.status,429);assert.equal(decode(api.Failure,await denied.json()).code,'rate-limited');
   assert.equal((await limited.call('/api/v1/whoami',undefined,{method:'GET',token:limited.tokens.alice})).status,200);
  }finally{await limited.stop();}
 });
 it('actual reverse proxy preserves no-store and identities while allowlisted logs omit body/key/token canaries',async()=>{
  const rows=[];const proxy=http.createServer((request,response)=>{
   const started=Date.now();const outgoing=http.request({host:'127.0.0.1',port:f.port,path:request.url,method:request.method,headers:{...request.headers,host:`127.0.0.1:${f.port}`}},incoming=>{
    rows.push({route:'api',requestId:randomUUID(),status:incoming.statusCode,durationMs:Date.now()-started});response.writeHead(incoming.statusCode,incoming.headers);incoming.pipe(response);
   });outgoing.on('error',()=>{response.writeHead(503,{'Cache-Control':'no-store'});response.end();});request.pipe(outgoing);
  });await new Promise(resolve=>proxy.listen(0,'127.0.0.1',resolve));
  try{
   const base=`http://127.0.0.1:${proxy.address().port}`;const headers=token=>({Accept:UEBA_MEDIA_TYPE,Authorization:'Bearer '+token,'X-Haystack-Version':'1.0.0'});
   for(const [token,user] of [[f.tokens.alice,'alice'],[f.tokens.bot,'bot']]){const r=await fetch(base+'/api/v1/whoami',{headers:headers(token)});assert.equal(r.status,200);assert.equal(r.headers.get('cache-control'),'no-store');assert.equal(r.headers.get('content-type'),UEBA_MEDIA_TYPE);assert.equal(fromBinary(api.Identity,new Uint8Array(await r.arrayBuffer())).userId,user);}
   const title='LOG-TITLE-CANARY';const key='http:LOG-KEY-CANARY';const query='LOG-QUERY-CANARY';
   const writing={...headers(f.tokens.alice),'Content-Type':UEBA_MEDIA_TYPE};
   const put=await fetch(base+'/api/v1/put',{method:'POST',headers:writing,body:binary(api.PutRequest,new api.PutRequest(key,new api.DocumentPayload(document({title})),0,rid()))});assert.equal(put.status,200);
   for(const text of [query,'unknown:"'+query+'"'])await fetch(base+'/api/v1/search',{method:'POST',headers:writing,body:binary(api.SearchRequest,new api.SearchRequest(text,undefined,20,undefined,new api.SearchSort('key','asc')))});
   const logs=JSON.stringify(rows)+'\n'+f.output();for(const secret of [title,key,query,f.tokens.alice,f.tokens.bot,'Bearer '])assert.ok(!logs.includes(secret));
   assert.ok(f.logs().some(row=>row.route==='put'&&row.result==='ok'&&row.userId==='alice'));assert.equal(rows.length,5);
  }finally{await new Promise(resolve=>proxy.close(resolve));}
 });
 it('log rows name the caller of an authenticated cookie get, of a not-found failure and of a route that does not authenticate',async()=>{
  const cookie=(await login()).split(';')[0];assert.equal((await f.put('http:log-labels')).status,200);
  const session=decode(api.Identity,await(await f.call('/api/v1/whoami',undefined,{method:'GET',headers:{Cookie:cookie}})).json()).tokenId;
  const read=key=>f.call('/api/v1/get',encode(api.GetRequest,new api.GetRequest(key,undefined)),{headers:{Cookie:cookie}});
  assert.equal((await read('http:log-labels')).status,200);await fault(await read('http:log-labels-absent'),404,'not-found');
  assert.equal((await f.call('/api/v1/health',undefined,{method:'GET',headers:{Cookie:cookie}})).status,200);
  // Only this session's rows carry its token label; the process output arrives apart from the responses.
  const rows=()=>f.logs().filter(row=>row.tokenId===session).map(row=>[row.route,row.status,row.userId]);
  for(const end=Date.now()+1000;rows().length<4&&Date.now()<end;)await sleep(10);
  assert.deepEqual(rows(),[['whoami',200,'alice'],['get',200,'alice'],['get',404,'alice'],['health',200,'alice']]);
 });
 it('reload revocation and fail-closed invalid replacement, without session secret logging',async()=>{
  const canary='SECRET-QUERY-CANARY';await f.call('/api/v1/search',encode(api.SearchRequest,new api.SearchRequest(canary,undefined,20,undefined,new api.SearchSort('key','asc'))),{token:f.tokens.bot});
  await f.reload(auth=>{auth.users=auth.users.filter(x=>x.id!=='bot');});await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.bot}),401,'unauthorized');
  await f.reloadRefused(auth=>{auth.users[0].passwordHashFile='/missing-synthetic-password';});await fault(await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice}),503,'unavailable');
  assert.ok(!f.output().includes(f.tokens.alice));assert.ok(!f.output().includes(f.tokens.bot));assert.ok(!f.output().includes(canary));
  const allowed=new Set(['requestId','route','status','result','userId','tokenId','revision','durationMs']);assert.ok(f.logs().filter(row=>row.route!==ReloadProbeRoute).length>10);for(const row of f.logs()){for(const key of Object.keys(row))assert.ok(allowed.has(key));for(const key of ['requestId','route','status','result'])assert.ok(key in row);}
 });
});
