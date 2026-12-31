// Behavioral-Active / Blackbox-Group, specified generated browser boundary.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync, readdirSync} from 'node:fs';
import {createHash} from 'node:crypto';
import * as boundary from '../../web/dashboard/current-protocol.js';
import * as p from '../../web/dashboard/current/manure/api/index.js';
import {BaboonCodecContext,BaboonDecoderFailure,decodeUeba,encodeUeba,UEBA_MEDIA_TYPE} from '../../web/dashboard/current/BaboonSharedRuntime.js';
import { MAX_REPLY_BYTES, MAX_SMALL_REPLY_BYTES, NIL_REQUEST_ID, readUebaBody } from '../../web/dashboard/common.js';
import { decode, encode, serverReply } from './wire.mjs';
const headers={'Content-Type':UEBA_MEDIA_TYPE};
const ctx=BaboonCodecContext.Default;
const id='01234567-89ab-4def-8123-456789abcdef';
const artifactId='a'.repeat(32);

test('all 85 Baboon codec vectors pass strict browser schema validation',()=>{
  let count=0;
  for(const [name,type] of [['commands','ClientEnvelope'],['results','ServerEnvelope'],['content','ContentEnvelope'],['chunks','ChunkReceipt']]){
    const raw=readFileSync(new URL(`../../models/fixtures/${name}.json`,import.meta.url),'utf8');
    const vectors=JSON.parse(raw);vectors.forEach(v=>boundary.validate(type,v));count+=vectors.length;
  }
  assert.equal(count,85);
});

test('generated TypeScript codecs round-trip every golden vector of the sole current API',()=>{
  assert.deepEqual(readdirSync(new URL('../../models/',import.meta.url)).filter(name=>name.endsWith('.baboon')),['manure.baboon']);
  assert.equal(p.ClientEnvelope.BaboonDomainVersion,'1.0.0');
  assert.equal(readdirSync(new URL('../../generated/typescript/manure/api/',import.meta.url)).some(name=>/^v\d|^from_/.test(name)),false);
  let count=0;
  for(const [name,type] of [['commands',p.ClientEnvelope],['results',p.ServerEnvelope],['content',p.ContentEnvelope],['chunks',p.ChunkReceipt]]){
    const vectors=JSON.parse(readFileSync(new URL(`../../models/fixtures/${name}.json`,import.meta.url),'utf8'));
    for(const vector of vectors)assert.deepEqual(decode(type,encode(type,vector)),vector,`${name}: UEBA round trip`);
    count+=vectors.length;
  }
  assert.equal(count,85);
});

test('generated chunk codec preserves signed integer limits and rejects overflow',()=>{
  const codec=p.ChunkReceipt_JsonCodec.instance;
  const receipt={path:'f',offset:'-9223372036854775808',length:2147483647,receivedBytes:'9223372036854775807'};
  assert.deepEqual(codec.encode(ctx,codec.decode(ctx,receipt)),receipt);
  for(const offset of ['-9223372036854775809','9223372036854775808']){
    assert.throws(()=>codec.decode(ctx,{...receipt,offset}),BaboonDecoderFailure);
  }
  assert.throws(()=>codec.decode(ctx,{...receipt,length:2147483648}),BaboonDecoderFailure);
});

test('rejects incomplete or multiple values, invalid UTF-8 and an invalid compact header without exposing fields',async()=>{
  const descriptor=boundary.whoami();
  const result={Identity:{principal:{userId:'é𐐀',tokenId:'__proto__',principalType:'Human'}}};
  const valid=async (_url,opts)=>serverReply(decode(p.ClientEnvelope,opts.body).requestId,result);
  assert.deepEqual(await boundary.request(valid,descriptor),{user_id:'é𐐀',token_id:'__proto__',principal_type:'human'});
  for (const corrupt of [b=>b.subarray(0,-1), b=>Buffer.concat([b,b]), b=>{b[0]=255;return b;},
    b=>{b[b.indexOf('é𐐀')]=255;return b;}]) {
    await assert.rejects(boundary.request(async (...args)=>new Response(corrupt(Buffer.from(await (await valid(...args)).arrayBuffer())),{headers}),descriptor),/bad-response/);
  }
});

// Regression: one valid page of UTF-8 metadata can exceed the server's request-body limit.
test('a full search page preserves multi-byte tags and project paths through the dashboard projection',async()=>{
  const count=200, tags=Array.from({length:32},(_,i)=>'🍞'.repeat(126)+i), projectPath='🍞'.repeat(2048);
  const hits=Array.from({length:count},(_,i)=>{
    const artifactId=(i+1).toString(16).padStart(32,'0');
    const artifact=new p.Artifact(artifactId,'bread',p.ArtifactKind.File,p.Visibility.Internal,p.ArtifactState.Ready,
      'a','2020-01-01T00:00:00Z',undefined,1n,1,`https://${artifactId}.invalid/`,tags,undefined,projectPath);
    return new p.SearchHit(artifact,'1','1','manure-metadata-paths-v2',undefined,undefined,[new p.SearchEvidence(p.EvidenceField.Name,undefined,'bread',1)],1);
  });
  const fetch=async (_url,opts)=>{
    const request=decodeUeba(p.ClientEnvelope.binCodec(),opts.body);
    assert.equal(request.command.query.limit,count);
    const page=new p.SearchPage(hits,BigInt(count),p.SearchCountScope.ExactMatches,undefined,undefined,0n);
    const bytes=encodeUeba(p.ServerEnvelope.binCodec(),new p.ServerEnvelope(request.requestId,new p.Result_SearchResults(page)));
    return new Response(new ReadableStream({start(controller){
      controller.enqueue(bytes.subarray(0,bytes.length-1));controller.enqueue(bytes.subarray(-1));controller.close();
    }}),{headers});
  };
  const result=await boundary.request(fetch,boundary.search({q:'bread',mode:'lexical',tags:[]},count));
  assert.deepEqual(result.hits.map(hit=>hit.artifact.artifact_id),hits.map(hit=>hit.artifact.artifactId));
  assert.deepEqual(result.hits.at(-1).artifact.tags,tags);
  assert.equal(result.hits.at(-1).artifact.project_path,projectPath);
});

// A directory accepted with a 16 MiB request limit must still be inspectable while uploading.
test('manifest and upload progress retain every path of a large multi-byte directory',async()=>{
  const part='合'.repeat(80), paths=Array.from({length:9000},(_,i)=>`${part}/${part}/${i}`);
  const empty=createHash('sha256').digest('hex');
  const files=paths.map(path=>new p.ManifestEntry_File(path,0n,empty));
  const progress=paths.map(path=>new p.FileProgress(path,0n,0n,[]));
  for(const [descriptor,answer] of [
    [boundary.manifest(artifactId),new p.Result_ArtifactManifest(new p.Manifest(artifactId,p.ArtifactState.Uploading,files))],
    [boundary.uploadStatus(artifactId),new p.Result_UploadProgress(new p.UploadStatus(artifactId,p.ArtifactState.Uploading,1048576,progress))]
  ]) {
    const result=await boundary.request(async (_url,opts)=>{
      const request=decodeUeba(p.ClientEnvelope.binCodec(),opts.body);
      return new Response(encodeUeba(p.ServerEnvelope.binCodec(),new p.ServerEnvelope(request.requestId,answer)),{headers});
    },descriptor);
    assert.deepEqual(result.files.map(file=>file.path),paths);
  }
});

test('oversized replies are refused and cancelled while streaming, independent of declared length',async()=>{
  const management=response=>boundary.request(async()=>response,boundary.whoami());
  for(const [limit,status,read] of [[MAX_REPLY_BYTES,200,management],[MAX_SMALL_REPLY_BYTES,503,management],[MAX_SMALL_REPLY_BYTES,200,readUebaBody]]) {
    let cancelled=false,readPastLimit=false;
    const response=new Response(new ReadableStream({
      start(controller){controller.enqueue(new Uint8Array(limit));},
      pull(controller){
        if(readPastLimit) return controller.close();
        readPastLimit=true;controller.enqueue(new Uint8Array([0]));
      },
      cancel(){cancelled=true;}
    },{highWaterMark:0}),{status,headers:{...headers,'Content-Length':'2'}});
    await assert.rejects(read(response),/bad-response/);
    assert.equal(readPastLimit,true,'the full budget is allowed before checking for another byte');
    assert.equal(cancelled,true);
  }
});

test('strict browser schema rejects i64 numbers, wrong enums, keys and surrogate strings',()=>{
  const receipt={path:'f',offset:'9007199254740993',length:1,receivedBytes:'9223372036854775807'};
  boundary.validate('ChunkReceipt',receipt);
  for(const offset of [1,true,'01','-0','1.0','9223372036854775808'])assert.throws(()=>boundary.validate('ChunkReceipt',{...receipt,offset}));
  for(const bad of [{...receipt,length:true},{...receipt,extra:1},{...receipt,path:'\ud800'}])assert.throws(()=>boundary.validate('ChunkReceipt',bad));
  assert.throws(()=>boundary.validate('ClientEnvelope',{requestId:id,apiVersion:'1.0.0',command:{Whoami:{},Logout:{}}}));
  assert.throws(()=>boundary.validate('ArtifactKind','dir'));
});

test('dashboard builders use current generated commands with exact catalogue and tri-state patch',()=>{
  const state={q:' A\u0000Straße ',includeExpired:false,visibility:'external',itemState:'ready',sort:'created_by_user',direction:'desc',tags:[],hostname:null,projectPath:null};
  const descriptor=boundary.catalogue('position',state,25);
  const command=descriptor[0];
  assert.ok(command instanceof p.Command_ListArtifacts);
  assert.equal(command.query.query,state.q);assert.equal(command.query.sort,p.CatalogueSort.CreatedByUser);
  assert.equal(command.query.direction,p.SortDirection.Desc);assert.equal(command.query.cursor,'position');
  assert.ok(boundary.access(artifactId,'external')[0].patch.expiry instanceof p.ExpiryChange_Keep);
  for(const descriptor of [boundary.whoami(),boundary.login('secret'),boundary.logout(),boundary.artifact(artifactId),boundary.manifest(artifactId),boundary.grant(artifactId),boundary.remove(artifactId),boundary.access(artifactId,'public'),boundary.rotate(artifactId)]){
    boundary.validate('ClientEnvelope',p.ClientEnvelope_JsonCodec.instance.encode(ctx,new p.ClientEnvelope(id,'1.0.0',descriptor[0])));
  }
});

test('request correlates generated result and never accepts wrong or legacy responses',async()=>{
  let sent;
  const fetch=async(url,opts)=>{
    sent={url,opts};const req=decodeUeba(p.ClientEnvelope.binCodec(),opts.body);
    assert.ok(req.command instanceof p.Command_Whoami);
    assert.equal(opts.headers.Accept,UEBA_MEDIA_TYPE);assert.equal(opts.headers['Content-Type'],UEBA_MEDIA_TYPE);
    const reply=new p.ServerEnvelope(req.requestId,new p.Result_Identity(new p.Principal('u','t',p.PrincipalType.Human)));
    return new Response(encodeUeba(p.ServerEnvelope.binCodec(),reply),{headers});
  };
  const result=await boundary.request(fetch,boundary.whoami());
  assert.equal(sent.url,'/api/current');assert.equal(sent.opts.method,'POST');assert.equal(sent.opts.credentials,'same-origin');
  assert.equal(result.user_id,'u');assert.equal(result.principal_type,'human');
  const identity={Identity:{principal:{userId:'u',tokenId:'t',principalType:'Human'}}};
  for(const wrong of [requestId=>Response.json({user_id:'legacy'}), requestId=>Response.json({requestId,result:identity}),
    requestId=>new Response(JSON.stringify({requestId,result:identity}),{headers}), requestId=>serverReply(requestId,{Ok:{}}),
    ()=>serverReply(id,identity),requestId=>new Response(encode(p.ServerEnvelope,{requestId,result:identity}),{headers:{'Content-Type':'application/json'}}),
    requestId=>new Response(encode(p.ServerEnvelope,{requestId,result:identity}),{headers:{'Content-Type':UEBA_MEDIA_TYPE+'; charset=utf-8'}})]){
    await assert.rejects(boundary.request(async(_url,opts)=>wrong(decode(p.ClientEnvelope,opts.body).requestId),boundary.whoami()),/bad-response/);
  }
});

test('errors expose enumerated code only, not untrusted secret-bearing messages',async()=>{
  const fetch=async(_url,opts)=>{
    const req=decode(p.ClientEnvelope,opts.body);
    return serverReply(req.requestId,{Error:{failure:{code:'Unauthorized',message:'CANARY-secret',retryAfterSeconds:null}}},401);
  };
  await assert.rejects(boundary.request(fetch,boundary.whoami()),error=>error.message==='unauthorized'&&error.status===401&&!String(error).includes('CANARY'));
});

test('chunk failures are nil-id refusals, never a receipt or another command’s failure',async()=>{
  const result={Error:{failure:{code:'ChunkConflict',message:'CANARY-secret',retryAfterSeconds:null}}};
  const upload=response=>boundary.putChunk(async()=>response,artifactId,'f',0,new Blob(['x']),'a'.repeat(64));
  await assert.rejects(upload(serverReply(NIL_REQUEST_ID,result,409)),error=>error.message==='chunk-conflict'&&error.status===409);
  await assert.rejects(upload(serverReply(id,result,409)),/bad-response/);
  await assert.rejects(upload(Response.json({requestId:NIL_REQUEST_ID,result},{status:409})),/bad-response/);
  await assert.rejects(upload(serverReply(NIL_REQUEST_ID,result)),/bad-response/);
});

test('opted-in insecure HTTP context does not require secure-only crypto.randomUUID',()=>{
  const original=Object.getOwnPropertyDescriptor(globalThis,'crypto');
  const getRandomValues=crypto.getRandomValues.bind(crypto);
  try {
    Object.defineProperty(globalThis,'crypto',{configurable:true,value:{getRandomValues}});
    assert.equal(typeof crypto.randomUUID,'undefined');
    const first=boundary.requestId(),second=boundary.requestId();
    assert.match(first,/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    assert.notEqual(first,second);
  } finally { Object.defineProperty(globalThis,'crypto',original); }
});


test('search goldens carry actual published space distinct from profile and lexical HEAD nulls',()=>{
  const vectors=JSON.parse(readFileSync(new URL('../../models/fixtures/results.json',import.meta.url),'utf8'));
  const pages=vectors.filter(v=>v.result.SearchResults).map(v=>p.ServerEnvelope_JsonCodec.instance.decode(ctx,v).result.page);
  assert.equal(pages.length,2);
  const [published,head]=pages;
  assert.equal(published.hits[0].embeddingProfile,'b'.repeat(64));
  assert.equal(published.hits[0].embeddingSpace,'c'.repeat(64));
  assert.equal(head.hits[0].embeddingProfile,undefined);assert.equal(head.hits[0].embeddingSpace,undefined);
  assert.equal(vectors.filter(v=>v.result.SearchResults)[1].result.SearchResults.page.hits[0].embeddingProfile,null);
  assert.equal(vectors.filter(v=>v.result.SearchResults)[1].result.SearchResults.page.hits[0].embeddingSpace,null);
  assert.equal(published.countScope,p.SearchCountScope.CandidateWindow);
  assert.equal(head.countScope,p.SearchCountScope.ExactMatches);
  const missing=structuredClone(vectors.find(v=>v.result.SearchResults));
  delete missing.result.SearchResults.page.hits[0].embeddingSpace;
  assert.throws(()=>boundary.validate('ServerEnvelope',missing),/bad-response/);
});

// Specified contract: retrieval is a separate typed Search command, never a
// catalogue query with a different label or a hand-decoded response.
test('dashboard retrieval descriptor and projected enums use generated current Search codecs',()=>{
  const descriptor=boundary.search({q:'hayneedle',mode:'hybrid',visibility:'external',kind:'dir',createdByUser:'owner',tags:[],hostname:null,projectPath:null},25);
  assert.ok(descriptor[0] instanceof p.Command_Search);
  assert.equal(descriptor[0].query.mode,p.SearchMode.Hybrid);
  assert.equal(descriptor[0].query.filter.kind,p.ArtifactKind.Directory);
  assert.equal(descriptor[0].query.filter.visibility,p.Visibility.External);
  assert.equal(descriptor[0].query.filter.createdByUser,'owner');
  assert.equal(descriptor[0].query.cursor,undefined);
  assert.equal(descriptor[0].query.limit,25);
  boundary.validate('ClientEnvelope',p.ClientEnvelope_JsonCodec.instance.encode(ctx,new p.ClientEnvelope(id,'1.0.0',descriptor[0])));
  assert.ok(boundary.capabilities()[0] instanceof p.Command_GetCapabilities);
  const vectors=JSON.parse(readFileSync(new URL('../../models/fixtures/results.json',import.meta.url),'utf8'));
  for(const mode of ['Path','Subdomain']) {
    const reply=structuredClone(vectors.find(v=>v.result.CapabilityInfo));
    reply.result.CapabilityInfo.capabilities.contentMode=mode;
    const capabilities=boundary.capabilities()[2](p.ServerEnvelope_JsonCodec.instance.decode(ctx,reply).result);
    assert.equal(capabilities.content_mode,mode.toLowerCase());
  }
  const pages=vectors.filter(v=>v.result.SearchResults).map(v=>descriptor[2](p.ServerEnvelope_JsonCodec.instance.decode(ctx,v).result));
  assert.equal(pages[0].count_scope,'candidatewindow');
  assert.equal(pages[1].count_scope,'exactmatches');
  assert.equal(pages[0].hits[0].evidence[0].field,'name');
  assert.equal(pages[0].hits[0].artifact.kind,'dir');
});


test('metadata adapters append every required wire field, absent values explicitly empty/null',()=>{
  for(const metadata of [{tags:[],hostname:null,projectPath:null},{tags:['A',' a '],hostname:'HOST.Example',projectPath:' /work/A '}]) {
    const state={...boundary.parseExpression('text:needle'),...metadata};
    for(const descriptor of [boundary.catalogue(null,state,25),boundary.search({...state,mode:'lexical'},25)]) {
      const wire=decode(p.ClientEnvelope,encodeUeba(p.ClientEnvelope.binCodec(),new p.ClientEnvelope(id,p.ClientEnvelope.BaboonDomainVersion,descriptor[0])));
      boundary.validate('ClientEnvelope',wire);
      const plan=wire.command.ListArtifacts ? wire.command.ListArtifacts.query : wire.command.Search.query.filter;
      for(const [key,value] of Object.entries(metadata)) assert.deepEqual(plan[key],value,key);
    }
  }
  const upload=boundary.initUpload({name:'file.txt',size:1},'public','a'.repeat(64),null,[]);
  const wire=decode(p.ClientEnvelope,encodeUeba(p.ClientEnvelope.binCodec(),new p.ClientEnvelope(id,p.ClientEnvelope.BaboonDomainVersion,upload[0])));
  boundary.validate('ClientEnvelope',wire);
  assert.deepEqual(wire.command.InitUpload.tags,[]);
  assert.equal(wire.command.InitUpload.hostname,null);
  assert.equal(wire.command.InitUpload.projectPath,null);
});
