// Behavioral/Blackbox/Good-Communication: disposable process and an owned store only: PostgreSQL, or ClickHouse when
// the runner's HAYSTACK_TEST_STORAGE says so (the same cases on both; a lane whose store the runner did not provide fails).
import assert from 'node:assert/strict';
import net from 'node:net';
import http from 'node:http';
import pg from 'pg';
import os from 'node:os';
import path from 'node:path';
import {mkdtemp,readFile,writeFile,rename} from 'node:fs/promises';
import {spawn,execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {once} from 'node:events';
import {randomBytes,createHash,pbkdf2} from 'node:crypto';
import {fileURLToPath} from 'node:url';
import * as api from '../../generated/typescript/haystack/api/index.ts';
import {BaboonCodecContext,decodeUeba,encodeUeba,UEBA_MEDIA_TYPE} from '../../generated/typescript/BaboonSharedRuntime.ts';
import {decodeAccountResponse,encodeAccountRequest} from '../../../shared/account-web/account-ueba.js';
import {ownedServer,createDatabase} from './clickhouse-lane.mjs';
export {api,UEBA_MEDIA_TYPE};
export const context=BaboonCodecContext.Default;
export const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../../..');
export const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
export const rid=()=>{const bytes=randomBytes(16);let stamp=BigInt(Date.now());for(let i=5;i>=0;i--){bytes[i]=Number(stamp&255n);stamp>>=8n;}bytes[6]=(bytes[6]&15)|112;bytes[8]=(bytes[8]&63)|128;const h=bytes.toString('hex');return `${h.slice(0,8)}-${h.slice(8,12)}-${h.slice(12,16)}-${h.slice(16,20)}-${h.slice(20)}`;};
export const document=(over={})=>JSON.stringify({title:'t',description:'d',fields:{},type:'fact',status:'actual',importance:'low','human-attention':'cleared',links:[],tags:[],...over});
// Keep the fixture's JSON projections for the cases comparing object shapes and for the real CLI leg.
// A structured HTTP body or WS message is always one compact value, never this projection.
export const encode=(Type,value)=>Type.jsonCodec().encode(context,value);
export const decode=(Type,value)=>Type.jsonCodec().decode(context,value);
export const binary=(Type,value)=>encodeUeba(Type.binCodec(),value);
export const fromBinary=(Type,bytes)=>decodeUeba(Type.binCodec(),bytes);
export const liveMessage=(bytes,isBinary)=>{
  assert.equal(isBinary,true,'live messages must be binary');
  return fromBinary(api.LiveFrame,bytes);
};
const endpoints=new Map([
  ['/api/versions',[null,api.VersionInfo]],['/api/v1/health',[null,api.Ack]],
  ['/api/v1/login',[api.LoginRequest,api.LoginResult]],['/api/v1/logout',[null,api.Ack]],['/api/v1/whoami',[null,api.Identity]],
  ['/api/v1/get',[api.GetRequest,api.Item]],['/api/v1/put',[api.PutRequest,api.PutResult]],
  ['/api/v1/history',[api.HistoryRequest,api.HistoryResult]],['/api/v1/search',[api.SearchRequest,api.SearchResult]],
  ['/api/v1/find',[api.FindRequest,api.FindResult]],['/api/v1/find-analyze',[api.QueryRequest,api.AnalyzeResult]],
  ['/api/v1/query/analyze',[api.QueryRequest,api.AnalyzeResult]],['/api/v1/complete',[api.QueryRequest,api.CompletionResult]],
  ['/api/v1/values',[api.ValuesRequest,api.ValuesResult]],['/api/v1/retrieve',[api.RetrieveRequest,api.RetrieveResult]],
  ['/api/v1/capabilities',[null,api.RetrievalCapabilities]]
]);
export function requestBody(route,value,method='POST'){
  if(value===undefined||value instanceof Uint8Array)return value;
  const path=route.split('?')[0];
  if(path.startsWith('/api/account/'))return encodeAccountRequest(method,path,value);
  const [Type]=endpoints.get(path);
  return binary(Type,decode(Type,value));
}
export function projected(response,route,method='POST'){
  assert.equal(response.headers.get('content-type'),UEBA_MEDIA_TYPE,`${route} HTTP ${response.status}`);
  response.json=async()=>{
    const path=route.split('?')[0];const bytes=new Uint8Array(await response.arrayBuffer());
    if(path.startsWith('/api/account/'))return decodeAccountResponse(method,path,response.status,bytes);
    const Type=response.ok?endpoints.get(path)[1]:api.Failure;
    return encode(Type,fromBinary(Type,bytes));
  };
  return response;
}
export async function passwordHash(value){const salt=randomBytes(16);const rounds=600000;return `pbkdf2-sha256$${rounds}$${salt.toString('base64')}$${(await promisify(pbkdf2)(value,salt,rounds,32,'sha256')).toString('base64')}`;}
// One production-strength PBKDF2 derivation per process: every fixture human shares this password.
const fixturePassword=randomBytes(24).toString('base64url');
const fixturePasswordHash=passwordHash(fixturePassword);
export const ReadinessMs=15000;
// The agent whose configured token marks each configuration write; the deadline and polling interval of waiting for it.
const ReloadMarker='reload-marker';
const ReloadDeadlineMs=10000;
const ReloadPollMs=20;
// Waits for a configuration write probe this route only, so that request-log assertions can leave their rows out.
export const ReloadProbeRoute='capabilities';
const ReloadProbePath='/api/v1/capabilities';
// A Host no configuration allows: an accepted configuration refuses it (403) before any credential or database work; a
// published refusal of the configuration answers every request 503.
const RefusalProbeHost='reload-refusal-probe.invalid';
export function ownedDescriptor(provisioned,databaseName){
  if(!provisioned||typeof provisioned!=='object'||Array.isArray(provisioned)||Object.keys(provisioned).sort().join(',')!=='jdbcUrl,passwordFile,user')throw new Error('invalid fixture database descriptor');
  for(const key of ['jdbcUrl','passwordFile','user'])if(typeof provisioned[key]!=='string'||!provisioned[key].length)throw new Error('invalid fixture database descriptor');
  if(!provisioned.jdbcUrl.startsWith('jdbc:postgresql://'))throw new Error('invalid fixture database descriptor');
  const target=new URL(provisioned.jdbcUrl.slice(5));
  if(!['127.0.0.1','localhost','[::1]'].includes(target.hostname)||target.pathname!=='/'+databaseName||target.username||target.password||target.search||target.hash||!path.isAbsolute(provisioned.passwordFile))throw new Error('invalid fixture database descriptor');
  return provisioned;
}
/** The store a run's servers keep their state in, by the runner's HAYSTACK_TEST_STORAGE: PostgreSQL without it. */
export function storageLane(value){if(value===undefined||value==='postgresql')return 'postgresql';if(value==='clickhouse')return 'clickhouse';throw new Error('HAYSTACK_TEST_STORAGE must be postgresql or clickhouse');}
export async function freePort(){const server=net.createServer();await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const port=server.address().port;await new Promise(resolve=>server.close(resolve));return port;}
// humans: password users, each with its own token and hash file. serverCommand
// and a restart's readiness deadline are injected only by fixture-safety tests.
export async function fixture(overrides={},configure=async()=>{},{humans=['alice'],serverCommand=process.env.HAYSTACK_SERVER_COMMAND}={}){
  const lane=storageLane(process.env.HAYSTACK_TEST_STORAGE);
  // The lane's interlock, before anything is created or asked: the ClickHouse server the runner's marker names, or
  // the runner's word that the PostgreSQL cluster is its own.
  const clickhouse=lane==='clickhouse'?await ownedServer(process.env):undefined;
  if(lane==='postgresql')assert.equal(process.env.HAYSTACK_OWNED_TEST_DB,'1','run scripts/test-current.sh with its owned PostgreSQL; no arbitrary data reads');
  assert.ok(serverCommand,'explicit JVM/native command required');
  const dir=await mkdtemp(path.join(os.tmpdir(),'haystack-current-'));
  const tokens=Object.fromEntries([...humans,'bot'].map(name=>[name,randomBytes(32).toString('base64url')]));
  for(const [name,token] of Object.entries(tokens))await writeFile(path.join(dir,name+'.sha'),createHash('sha256').update(token,'ascii').digest('hex')+'\n',{mode:0o600});
  const passwords=Object.fromEntries(humans.map(name=>[name,fixturePassword]));
  for(const name of humans)await writeFile(path.join(dir,name+'.password'),await fixturePasswordHash+'\n',{mode:0o600});
  const port=await freePort();const base=`http://127.0.0.1:${port}`;
  const config=JSON.parse(await readFile(path.join(root,'haystack/docs/scala-config.example.json'),'utf8'));
  Object.assign(config,{listenPort:port,webRoot:null,authReloadMs:100});
  const databaseName='haystack_current_'+randomBytes(8).toString('hex');
  let database;let dropped=false;let dropDatabase=async()=>{};
  const helper=process.env.HAYSTACK_TEST_PROVISION_COMMAND;
  const invokeHelper=async args=>{
    if(!path.isAbsolute(helper))throw new Error('provision helper must be an absolute executable path');
    let output;try{output=await promisify(execFile)(helper,args,{encoding:'buffer',timeout:10000,killSignal:'SIGKILL',maxBuffer:16384});}catch{throw new Error('owned fixture provisioning command failed; no runtime-identity fallback');}
    try{return JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(output.stdout));}catch{throw new Error('invalid owned fixture provisioning response');}
  };
  if(lane==='clickhouse'){
    // A database of this server's own on the owned ClickHouse server, removed with all it holds when the server stops.
    const created=await createDatabase(clickhouse,databaseName);
    dropDatabase=async()=>{if(dropped)return;await created.drop();dropped=true;};
    // The configuration selects ClickHouse and has no PostgreSQL section. Cases name a server's store by its
    // configuration's `database` (one hands it to a second server): on this lane that member is the section of the
    // selected store, and it is not enumerable, so the file written has `storage` and `clickhouse` only.
    delete config.database;
    Object.assign(config,{storage:'clickhouse',clickhouse:created.section});
    Object.defineProperty(config,'database',{get(){return this.clickhouse;},set(section){this.clickhouse=section;}});
  }else if(helper){
    dropDatabase=async()=>{if(dropped)return;const response=await invokeHelper(['--drop',databaseName]);if(!response||typeof response!=='object'||Array.isArray(response)||Object.keys(response).length)throw new Error('invalid owned fixture cleanup response');dropped=true;};
    try{
      const provisioned=ownedDescriptor(await invokeHelper([databaseName]),databaseName);
      if((await readFile(provisioned.passwordFile)).length===0)throw new Error('invalid fixture database descriptor');
      database=provisioned;
    }catch{let clean=true;try{await dropDatabase();}catch{clean=false;}throw new Error(clean?'owned fixture provisioning failed; no runtime-identity fallback':'owned fixture provisioning and cleanup failed; no runtime-identity fallback');}
  }else{
    assert.equal(process.env.HAYSTACK_FIXTURE_ADMIN_AUTHORIZED,'1','direct CREATE DATABASE needs explicit owned fixture-admin authorization');
    const databaseUrl=new URL(process.env.HAYSTACK_TEST_JDBC.replace(/^jdbc:/,''));
    const admin=()=>new pg.Client({host:databaseUrl.hostname,port:Number(databaseUrl.port),database:databaseUrl.pathname.slice(1),user:process.env.HAYSTACK_TEST_DB_USER,password});
    const password=(await readFile(process.env.HAYSTACK_TEST_DB_PASSWORD_FILE,'utf8')).trimEnd();
    const command=async sql=>{const client=admin();await client.connect();try{await client.query(sql);}finally{await client.end();}};
    await command('CREATE DATABASE "'+databaseName+'"');
    dropDatabase=async()=>{if(dropped)return;await command('DROP DATABASE "'+databaseName+'" WITH (FORCE)');dropped=true;};
    database={jdbcUrl:process.env.HAYSTACK_TEST_JDBC.replace(/\/[^/]+$/,'/'+databaseName),user:process.env.HAYSTACK_TEST_DB_USER,passwordFile:process.env.HAYSTACK_TEST_DB_PASSWORD_FILE};
  }
  if(database)Object.assign(config.database,database);
  Object.assign(config.auth,{cookieSecure:false,allowedHosts:['127.0.0.1','localhost','haystack.test'],allowedOrigins:[base,'http://allowed.test'],insecureHttpOrigins:[],rateLimit:{windowMs:60000,max:10000},users:[
    ...humans.map(name=>({id:name,type:'human',displayName:name[0].toUpperCase()+name.slice(1),login:name,passwordHashFile:path.join(dir,name+'.password'),enabled:true,tokens:[{id:'browser',hashFile:path.join(dir,name+'.sha')}]})),
    {id:'bot',type:'agent',displayName:'Bot',enabled:true,tokens:[{id:'default',hashFile:path.join(dir,'bot.sha')}]},
  ],...overrides});
  Object.assign(config.retrieval,{approvedFieldPrefixes:['']});
  try{await configure(config,{dir,port,base});}catch(error){await dropDatabase();throw error;}
  const configPath=path.join(dir,'config.json');
  // The server applies a configuration write when its reload loop (authReloadMs) next loads it, which no fixed sleep
  // bounds. Every write carries a fresh configured token of a marker agent, written before the configuration: one
  // reload loads the configuration with the files it names and publishes it whole, so the write (and every file
  // written before it) is in force once that reload is published, which the marker token observes.
  let markerGeneration=0;let markerSecret;
  const mark=async()=>{
    markerGeneration+=1;markerSecret=randomBytes(32).toString('base64url');
    const hashFile=path.join(dir,`${ReloadMarker}-${markerGeneration}.sha`);
    await writeFile(hashFile,createHash('sha256').update(markerSecret,'ascii').digest('hex')+'\n',{mode:0o600,flag:'wx'});
    config.auth.users=[...config.auth.users.filter(user=>user.id!==ReloadMarker),{id:ReloadMarker,type:'agent',displayName:'Reload marker',enabled:true,tokens:[{id:'marker-'+markerGeneration,hashFile}]}];
  };
  const save=async()=>{await mark();await writeFile(configPath+'.tmp',JSON.stringify(config),{mode:0o600});await rename(configPath+'.tmp',configPath);};
  try{await save();}catch(error){await dropDatabase();throw error;}let processHandle;let output='';let errors='';
  // Whether the last write was refused: a refusal answers every request alike, so a further one cannot be observed.
  let refusedPublished=false;
  const start=async readinessMs=>{
    // A free-port observation is not a reservation. Never ask another process
    // for health or send it synthetic credentials if the bind was lost.
    await new Promise((resolve,reject)=>{const check=net.createServer();check.once('error',()=>reject(new Error('fixture listen port unavailable; refusing probes')));check.listen(port,'127.0.0.1',()=>check.close(error=>error?reject(error):resolve()));});
    let currentOutput='';let ownReady=false;refusedPublished=false;
    processHandle=spawn('/bin/sh',['-c','exec '+serverCommand+' serve "$1"','haystack-test',configPath],{cwd:root,stdio:['ignore','pipe','pipe']});
    processHandle.stdout.on('data',bytes=>{output+=bytes;currentOutput=(currentOutput+bytes.toString()).slice(-16384);ownReady ||= currentOutput.split(/\r?\n/u).includes('haystack: ready');});processHandle.stderr.on('data',bytes=>{errors+=bytes;});
    const deadline=Date.now()+readinessMs;let ready=false;
    while(Date.now()<deadline){if(processHandle.exitCode!==null||processHandle.signalCode!==null)throw new Error('server exited before readiness: '+output);if(ownReady){try{const r=await fetch(base+'/api/v1/health',{headers:{Connection:'close',Accept:UEBA_MEDIA_TYPE}});await r.arrayBuffer();if(r.ok&&processHandle.exitCode===null&&processHandle.signalCode===null){ready=true;break;}}catch{}}await sleep(50);}
    assert.ok(ready,'server readiness deadline');
  };
  const stop=async()=>{if(!processHandle)return [0,null];if(processHandle.exitCode!==null||processHandle.signalCode!==null)return [processHandle.exitCode,processHandle.signalCode];const exited=once(processHandle,'exit');processHandle.kill('SIGTERM');const timeout=setTimeout(()=>processHandle.kill('SIGKILL'),3000);const result=await exited;clearTimeout(timeout);return result;};
  try{await start(ReadinessMs);}catch(error){await stop();await dropDatabase();throw error;}
  const call=async(route,value,options={})=>{
    const method=options.method??'POST';const structured=route.startsWith('/api/');
    const body=structured?requestBody(route,value,method):JSON.stringify(value);
    const media=structured?{Accept:UEBA_MEDIA_TYPE,...(body===undefined?{}:{'Content-Type':UEBA_MEDIA_TYPE})}:{'Content-Type':'application/json'};
    const headers={...media,'X-Haystack-Version':'1.0.0',...(options.token?{Authorization:'Bearer '+options.token}:{}),...options.headers};
    const answer=Object.keys(headers).some(key=>key.toLowerCase()==='host')?await new Promise((resolve,reject)=>{
      const request=http.request(base+route,{method,headers},response=>{const chunks=[];response.on('data',chunk=>chunks.push(chunk));response.on('end',()=>{const responseHeaders=new Headers();for(let i=0;i<response.rawHeaders.length;i+=2)responseHeaders.append(response.rawHeaders[i],response.rawHeaders[i+1]);resolve(new Response(Buffer.concat(chunks),{status:response.statusCode,headers:responseHeaders}));});});
      request.on('error',reject);request.end(body);
    }):await fetch(base+route,{method,headers,...(body===undefined?{}:{body})});
    return structured?projected(answer,route,method):answer;
  };
  const login=async(headers={},name='alice')=>{
    const response=await call('/api/account/v1/login',{login:name,password:passwords[name]},{headers:{Origin:base,...headers}});
    assert.equal(response.status,200);return response;
  };
  // One probe under a wait's deadline: the request and its body are aborted at the deadline, and an answer completed
  // after it does not count (undefined).
  const probe=async(headers,deadline)=>{
    const remaining=deadline-performance.now();
    if(remaining<=0)return undefined;
    const signal=AbortSignal.timeout(Math.ceil(remaining));
    let status;
    try{
      status=await new Promise((resolve,reject)=>{
        const request=http.request({host:'127.0.0.1',port,path:ReloadProbePath,method:'GET',headers:{Accept:UEBA_MEDIA_TYPE,'X-Haystack-Version':'1.0.0',...headers},signal},response=>{
          response.on('data',()=>{});response.on('end',()=>resolve(response.statusCode));response.on('error',reject);
        });
        request.on('error',reject);request.end();
      });
    }catch(error){if(signal.aborted)return undefined;throw error;}
    return performance.now()<deadline?status:undefined;
  };
  const awaitProbe=async(headers,expected,what)=>{
    const deadline=performance.now()+ReloadDeadlineMs;let last='none';
    for(;;){
      const status=await probe(headers,deadline);
      if(status===undefined)break;
      if(status===expected)return;
      last=status;
      if(performance.now()+ReloadPollMs>=deadline)break;
      await sleep(ReloadPollMs);
    }
    throw new Error(`${what} not observed within ${ReloadDeadlineMs} ms (last probe answer: ${last})`);
  };
  /** Until `secret`, a configured token, authenticates: the published configuration is one loaded after its digest. */
  const untilAuthenticates=(secret,what)=>awaitProbe({Authorization:'Bearer '+secret},200,what);
  const accepted=async()=>{await untilAuthenticates(markerSecret,'acceptance of the configuration write (its reload marker)');refusedPublished=false;};
  // The product names no configuration in a refusal: every request is answered 503 "unavailable", like a database
  // failure. The write is checked to be refused by its content with the server's own check-config (the loading step a
  // reload runs before any database work; every file it names is immutable once written), and a refusal is observed by a
  // probe that needs no database. Not excluded: a reload cycle that began before the write publishing a failure of its
  // database step after it.
  const refused=async()=>{
    if(refusedPublished)throw new Error('a refused configuration is already in force: a further refusal cannot be observed');
    const checked=await new Promise(resolve=>execFile('/bin/sh',['-c','exec '+serverCommand+' check-config "$1"','haystack-check',configPath],{timeout:ReloadDeadlineMs,killSignal:'SIGKILL'},(error,stdout,stderr)=>resolve({error,stderr:String(stderr)})));
    if(!checked.error||!checked.stderr.includes('stage=config'))throw new Error('configuration write expected to be refused is not refused by check-config');
    await awaitProbe({Host:RefusalProbeHost},503,'refusal of the configuration write');
    refusedPublished=true;
  };
  const put=(key,doc=document(),expected=0,id=rid(),token=tokens.bot)=>call('/api/v1/put',encode(api.PutRequest,new api.PutRequest(key,new api.DocumentPayload(doc),expected,id)),{token});
  return {dir,port,base,tokens,passwords,login,config,configPath,call,put,async stop(){const result=await stop();await dropDatabase();return result;},async restart(readinessMs=ReadinessMs){await stop();await start(readinessMs);},async reload(change){change(config.auth);await save();await accepted();},async save(){await save();await accepted();},async reloadRefused(change){change(config.auth);await save();await refused();},untilAuthenticates,logs:()=>output.split('\n').flatMap(line=>{try{return [JSON.parse(line)];}catch{return [];}}),output:()=>output+'\n'+errors};
}
