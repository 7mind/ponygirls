import {it,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {writeFile,rename} from 'node:fs/promises';
import path from 'node:path';
import {randomBytes,createHash} from 'node:crypto';
import {once} from 'node:events';
import WebSocket from 'ws';
import {fixture,api,encode,binary,requestBody,liveMessage,passwordHash,sleep} from './fixture.mjs';

const pair=response=>response.headers.get('set-cookie').split(';')[0];
const account=(f,cookie)=>f.call('/api/account/v1',undefined,{method:'GET',headers:{Cookie:cookie,'Sec-Fetch-Site':'same-origin'}});
const who=(f,credential)=>f.call('/api/v1/whoami',undefined,{method:'GET',...credential});
const actorHeaders=async(f,cookie)=>{const response=await account(f,cookie);assert.equal(response.status,200);return {'X-Account-Actor':(await response.json()).user.actor};};
const issue=async(f,cookie,name='terminal')=>f.call('/api/account/v1/tokens',{name,scopes:['api']},{headers:{Cookie:cookie,Origin:f.base,...await actorHeaders(f,cookie)}});
const revoke=async(f,cookie,id)=>f.call('/api/account/v1/tokens/'+encodeURIComponent(id)+'/revoke',{},{headers:{Cookie:cookie,Origin:f.base,...await actorHeaders(f,cookie)}});
const fault=async(response,status,code)=>{
 assert.equal(response.status,status);assert.equal(response.headers.get('cache-control'),'no-store');
 assert.deepEqual(await response.json(),{error:{code,message:code.replaceAll('-',' ')}});
};
// Atomic replacement of a file the configuration names; a fresh file is written exclusively, never over another.
const replace=async(file,content)=>{await writeFile(file+'.tmp',content,{mode:0o600});await rename(file+'.tmp',file);};
const fresh=async(file,content)=>{await writeFile(file,content,{mode:0o600,flag:'wx'});return file;};
const digest=secret=>createHash('sha256').update(secret,'ascii').digest('hex')+'\n';
// A configured token whose digest file alone is rewritten: it shows that a reload loaded the files after a rewrite.
let witnessFile;
// One server and database for the file; every case owns distinct password users.
let f;
before(async()=>{f=await fixture({},async(config,{dir})=>{config.auth.users.push({id:'bob',type:'human',displayName:'Bob',login:'bob',passwordHashFile:config.auth.users.find(user=>user.id==='owner').passwordHashFile,enabled:true,tokens:[]});
 witnessFile=path.join(dir,'reload-witness.sha');await writeFile(witnessFile,digest(randomBytes(32).toString('base64url')),{mode:0o600});
 config.auth.users.push({id:'reload-witness',type:'agent',displayName:'Reload witness',enabled:true,tokens:[{id:'witness',hashFile:witnessFile}]});},{humans:['session','issuer','owner','boundary','disabled','removed','replaced','fileonly','crossproc']});});
after(async()=>{await f?.stop();});

it('password browser sessions survive process restart, remain independent, and copied logout cookies fail',async()=>{
 const first=await f.login({},'session');const firstCookie=pair(first);const secondCookie=pair(await f.login({},'session'));
 assert.notEqual(firstCookie,secondCookie);assert.ok(!firstCookie.includes(f.tokens.session));
 for(const flag of ['HttpOnly','SameSite=Strict','Path=/','Max-Age=34560000'])assert.ok(first.headers.get('set-cookie').includes(flag));
 const user=(await first.json()).user;assert.deepEqual([user.id,user.login,user.displayName],['session','session','Session']);assert.match(user.actor,/^[0-9a-f]{64}$/u);
 await f.restart();assert.equal((await account(f,firstCookie)).status,200);assert.equal((await account(f,secondCookie)).status,200);
 const logout=await f.call('/api/account/v1/logout',{},{headers:{Cookie:firstCookie,Origin:f.base,...await actorHeaders(f,firstCookie)}});assert.equal(logout.status,200);assert.ok(logout.headers.get('set-cookie').includes('Max-Age=0'));
 assert.equal((await who(f,{headers:{Cookie:firstCookie}})).status,401);await fault(await account(f,firstCookie),401,'unauthorized');
 assert.equal((await account(f,secondCookie)).status,200);assert.equal((await who(f,{token:f.tokens.session})).status,200);
 await f.restart();assert.equal((await who(f,{headers:{Cookie:firstCookie}})).status,401);assert.equal((await account(f,secondCookie)).status,200);
});

it('account token issue is one-time, durable, browser-only, and separates every bearer from cookies',async()=>{
 const login=await f.login({},'issuer');const cookie=pair(login);const user=(await login.json()).user;const initial=await (await account(f,cookie)).json();
 assert.deepEqual(initial,{user,tokens:[{id:'browser',name:'browser',source:'configured',createdAt:null,revoked:false,scopes:['api']}],scopes:['api']});
 await fault(await f.call('/api/account/v1',undefined,{method:'GET',token:f.tokens.issuer,headers:{'Sec-Fetch-Site':'same-origin'}}),401,'unauthorized');
 assert.equal((await who(f,{headers:{Cookie:'haystack-dev='+f.tokens.issuer}})).status,401);
 assert.equal((await who(f,{token:cookie.split('=')[1]})).status,401);
 const minted=await issue(f,cookie);assert.equal(minted.status,200);const issued=await minted.json();assert.equal(issued.token.source,'issued');assert.equal(issued.token.name,'terminal');assert.deepEqual(issued.token.scopes,['api']);assert.ok(issued.token.createdAt);assert.match(issued.secret,/^[A-Za-z0-9_-]{43}$/u);
 assert.equal((await who(f,{token:issued.secret})).status,200);assert.equal((await who(f,{headers:{Cookie:'haystack-dev='+issued.secret}})).status,401);
 let view=await (await account(f,cookie)).json();assert.ok(!JSON.stringify(view).includes(issued.secret));assert.ok(!JSON.stringify(view).includes(f.tokens.issuer));assert.equal(view.tokens.length,2);
 await fault(await f.call('/api/account/v1/tokens',{name:'forbidden',scopes:['api']},{token:issued.secret,headers:{Origin:f.base}}),401,'unauthorized');
 await fault(await f.call('/api/account/v1/tokens',{name:'scope',scopes:['admin']},{headers:{Cookie:cookie,Origin:f.base}}),403,'forbidden');
 await f.restart();assert.equal((await who(f,{token:issued.secret})).status,200);
 await fault(await revoke(f,cookie,'browser'),403,'forbidden');assert.equal((await who(f,{token:f.tokens.issuer})).status,200);
 assert.equal((await revoke(f,cookie,issued.token.id)).status,200);assert.equal((await who(f,{token:issued.secret})).status,401);
 view=await (await account(f,cookie)).json();assert.equal(view.tokens.find(token=>token.id===issued.token.id).revoked,true);assert.ok(!JSON.stringify(view).includes(issued.secret));
 await f.restart();assert.equal((await who(f,{token:issued.secret})).status,401);
 for(const secret of [issued.secret,f.passwords.issuer,f.tokens.issuer,cookie.split('=')[1]])assert.ok(!f.output().includes(secret));
});

it('runtime token ownership and password-only human accounts cannot be bypassed by another session',async()=>{
 const owner=pair(await f.login({},'owner'));const issued=await (await issue(f,owner)).json();
 const response=await f.call('/api/account/v1/login',{login:'bob',password:f.passwords.owner},{headers:{Origin:f.base}});assert.equal(response.status,200);const bob=pair(response);
 const view=await (await account(f,bob)).json();assert.equal(view.user.id,'bob');assert.deepEqual(view.tokens,[]);
 const ownerActor=(await (await account(f,owner)).json()).user.actor;
 const bobIssued=await (await issue(f,bob,'bob terminal')).json();
 for(const [route,body] of [['/api/account/v1/tokens',{name:'wrong owner',scopes:['api']}],['/api/account/v1/tokens/'+bobIssued.token.id+'/revoke',{}],['/api/account/v1/logout',{}]])await fault(await f.call(route,body,{headers:{Cookie:bob,Origin:f.base,'X-Account-Actor':ownerActor}}),409,'conflict');
 assert.equal((await account(f,bob)).status,200);assert.equal((await who(f,{token:bobIssued.secret})).status,200);
 assert.equal((await (await account(f,bob)).json()).tokens.length,1,'stale actor cannot create a token for the replacement cookie owner');
 for(const actor of [undefined,'malformed'])await fault(await f.call('/api/account/v1/tokens',{name:'invalid actor',scopes:['api']},{headers:{Cookie:bob,Origin:f.base,...(actor===undefined?{}:{'X-Account-Actor':actor})}}),400,'invalid');
 await fault(await revoke(f,bob,issued.token.id),404,'not-found');assert.equal((await who(f,{token:issued.secret})).status,200);
 assert.equal((await revoke(f,owner,issued.token.id)).status,200);assert.equal((await who(f,{token:issued.secret})).status,401);
});

it('account boundary rejects ambiguous credentials, cross-authority origin, query strings and malformed UEBA',async()=>{
 const cookie=pair(await f.login({},'boundary'));
 const path='/api/account/v1/login';const valid=requestBody(path,{login:'boundary',password:f.passwords.boundary});
 for(const body of [Buffer.from('{"login":"boundary","login":"bob","password":"x"}'),Buffer.concat([valid,Buffer.from('extra')]),valid.slice(0,4)]){
  const failed=await f.call(path,body,{headers:{Origin:f.base}});await fault(failed,400,'invalid');assert.equal(failed.headers.get('set-cookie'),null);
 }
 await fault(await f.call(path,Buffer.alloc(16385),{headers:{Origin:f.base}}),413,'too-large');
 for(const login of ['boundary','unknown'])await fault(await f.call('/api/account/v1/login',{login,password:'incorrect'},{headers:{Origin:f.base}}),401,'unauthorized');
 await fault(await f.call('/api/account/v1?query=forbidden',undefined,{method:'GET',headers:{Cookie:cookie,'Sec-Fetch-Site':'same-origin'}}),400,'invalid');
 await fault(await f.call('/api/account/v1',undefined,{method:'GET',headers:{Cookie:cookie+'; '+cookie,'Sec-Fetch-Site':'same-origin'}}),401,'unauthorized');
 await fault(await f.call('/api/account/v1',undefined,{method:'GET',headers:{Cookie:cookie,Origin:'http://allowed.test'}}),403,'forbidden');
 await fault(await f.call('/api/account/v1/tokens',{name:'foreign',scopes:['api']},{headers:{Cookie:cookie,Origin:'http://evil.test'}}),403,'forbidden');
 await fault(await f.call('/api/account/v1/tokens',{name:'missing-origin',scopes:['api']},{headers:{Cookie:cookie}}),403,'forbidden');
 const legacy=await f.call('/api/v1/login',encode(api.LoginRequest,new api.LoginRequest(f.tokens.boundary)),{headers:{Origin:f.base}});assert.equal(legacy.status,401);assert.equal(legacy.headers.get('set-cookie'),null);
});

it('disabled and removed account credentials are durably invalidated rather than resurrected on re-enable',async()=>{
 for(const kind of ['disabled','removed']){
  const users=structuredClone(f.config.auth.users);const cookie=pair(await f.login({},kind));const issued=await (await issue(f,cookie)).json();
  await f.reload(auth=>{if(kind==='disabled')auth.users.find(user=>user.id===kind).enabled=false;else auth.users=auth.users.filter(user=>user.id!==kind);});
  assert.equal((await who(f,{headers:{Cookie:cookie}})).status,401);assert.equal((await who(f,{token:issued.secret})).status,401);assert.equal((await who(f,{token:f.tokens[kind]})).status,401);
  await f.reload(auth=>{auth.users=users;});await f.restart();
  assert.equal((await who(f,{headers:{Cookie:cookie}})).status,401);assert.equal((await who(f,{token:issued.secret})).status,401);assert.equal((await who(f,{token:f.tokens[kind]})).status,200);assert.equal((await f.login({},kind)).status,200);
 }
});

it('password replacement invalidates existing sessions and unavailable config is not reported as bad credentials',async()=>{
 const cookie=pair(await f.login({},'replaced'));const original=f.config.auth.users.find(user=>user.id==='replaced').passwordHashFile;
 // Each new hash is staged at a fresh path, named only by the configuration write that the fixture marks.
 const hashFile=user=>auth=>{auth.users.find(entry=>entry.id==='replaced').passwordHashFile=user;};
 const invalid=await fresh(path.join(f.dir,'replaced-invalid.password'),'invalid-synthetic-hash');await f.reloadRefused(hashFile(invalid));
 const unavailable=await account(f,cookie);await fault(unavailable,503,'unavailable');assert.equal(unavailable.headers.get('set-cookie'),null);
 await f.reload(hashFile(original));assert.equal((await account(f,cookie)).status,200);
 const replacement='synthetic-new-password';
 await f.reload(hashFile(await fresh(path.join(f.dir,'replaced-replacement.password'),await passwordHash(replacement)+'\n')));
 assert.equal((await who(f,{headers:{Cookie:cookie}})).status,401);
 await fault(await f.call('/api/account/v1/login',{login:'replaced',password:f.passwords.replaced},{headers:{Origin:f.base}}),401,'unauthorized');
 const next=await f.call('/api/account/v1/login',{login:'replaced',password:replacement},{headers:{Origin:f.base}});assert.equal(next.status,200);assert.equal((await account(f,pair(next))).status,200);
 await f.reload(hashFile(original));await f.restart();assert.equal((await who(f,{headers:{Cookie:cookie}})).status,401,'restoring an old hash must not revive deleted sessions');
});

it('a password hash file replaced alone, without a configuration rewrite, invalidates existing sessions',async()=>{
 const cookie=pair(await f.login({},'fileonly'));assert.equal((await account(f,cookie)).status,200);
 const replacement='synthetic-file-only-password';
 await replace(f.config.auth.users.find(user=>user.id==='fileonly').passwordHashFile,await passwordHash(replacement)+'\n');
 // The reload loop is one fiber: a cycle loads the configuration and every file it names (hash and digest files are
 // read at load, not per request), publishes, and only then does the next cycle begin. Witness one is written after
 // the hash; its token authenticating shows that a cycle which read it has published. Witness two is written after
 // that publication, so the cycle that publishes it is a later one, which began after the first had read witness one,
 // hence after the hash was replaced: it read the new hash, and its configuration is in force.
 for(const witness of ['one','two']){
  const secret=randomBytes(32).toString('base64url');await replace(witnessFile,digest(secret));
  await f.untilAuthenticates(secret,`reload witness ${witness}`);
 }
 assert.equal((await who(f,{headers:{Cookie:cookie}})).status,401);
 await fault(await f.call('/api/account/v1/login',{login:'fileonly',password:f.passwords.fileonly},{headers:{Origin:f.base}}),401,'unauthorized');
 assert.equal((await f.call('/api/account/v1/login',{login:'fileonly',password:replacement},{headers:{Origin:f.base}})).status,200);
});

it('cross-process logout is revalidated at live delivery and closes before any private changed frame',async()=>{
 let peer;let socket;try{
  peer=await fixture({},async(config,{base})=>{config.database=structuredClone(f.config.database);config.auth={...structuredClone(f.config.auth),allowedOrigins:[...f.config.auth.allowedOrigins,base]};});
  const cookie=pair(await f.login({},'crossproc'));const messages=[];
  socket=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Origin:f.base,Cookie:cookie}});socket.on('error',()=>{});socket.on('message',(...args)=>messages.push(liveMessage(...args)));await once(socket,'open');
  const established=once(socket,'message');socket.send(binary(api.LiveFrame,new api.LiveFrame('ping',undefined,undefined,'cross-process',1,undefined)));await established;
  const closed=once(socket,'close');const logout=await peer.call('/api/account/v1/logout',{},{headers:{Cookie:cookie,Origin:peer.base,...await actorHeaders(peer,cookie)}});assert.equal(logout.status,200);
  assert.equal((await f.put('live:private-after-peer-logout')).status,200);
  assert.equal((await Promise.race([closed,sleep(2000).then(()=>{throw new Error('cross-process session close deadline');})]))[0],4401);
  assert.equal(messages.filter(frame=>frame.kind==='changed').length,0);assert.equal((await who(f,{headers:{Cookie:cookie}})).status,401);
 }finally{socket?.terminate();await peer?.stop();}
});
