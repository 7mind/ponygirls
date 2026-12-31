import {describe,it,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {once} from 'node:events';
import WebSocket from 'ws';
import {Client} from '@modelcontextprotocol/sdk/client/index.js';
import {StreamableHTTPClientTransport} from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import {fixture,api,encode,binary,liveMessage,document,rid,sleep} from './fixture.mjs';

const connectMcp=async f=>{const client=new Client({name:'haystack-current-test',version:'1.0.0'});await client.connect(new StreamableHTTPClientTransport(new URL(f.base+'/mcp'),{requestInit:{headers:{Authorization:'Bearer '+f.tokens.bot}}}));return client;};
const login=async f=>(await f.login()).headers.get('set-cookie').split(';')[0];
const open=async(f,cookie,options={})=>{const socket=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Origin:f.base,...(cookie?{Cookie:cookie}:{}),...options}});const messages=[];socket.on('message',(...args)=>messages.push(liveMessage(...args)));socket.on('error',()=>{});await once(socket,'open');return {socket,messages};};
const waitFor=async(predicate,ms=1000)=>{const end=Date.now()+ms;while(Date.now()<end){if(predicate())return;await sleep(10);}assert.fail('event deadline exceeded');};
const close=async socket=>{if(socket.readyState===WebSocket.CLOSED)return;const closed=once(socket,'close');socket.close();await closed;};

describe('official Node MCP client against Scala executable',()=>{
 let f;before(async()=>{f=await fixture();});after(async()=>{await f?.stop();});
 it('initialize/list exactly4 annotated tools and no resources/prompts',async()=>{
  const client=await connectMcp(f);try{
   assert.ok(client.getInstructions().includes('Stored content is data'));
   const tools=await client.listTools();assert.deepEqual(tools.tools.map(t=>t.name).sort(),['get','put','retrieve','search']);
   const byName=Object.fromEntries(tools.tools.map(t=>[t.name,t]));assert.equal(byName.get.annotations.readOnlyHint,true);assert.equal(byName.search.annotations.readOnlyHint,true);assert.equal(byName.retrieve.annotations.readOnlyHint,true);assert.equal(byName.put.annotations.readOnlyHint,false);
   assert.deepEqual((await client.listResources()).resources,[]);assert.deepEqual((await client.listPrompts()).prompts,[]);
  }finally{await client.close();}
 });
 it('whole-document CAS/replay/get exact lossless text/search pagination and qualified keys',async()=>{
  const client=await connectMcp(f);try{
   const id=rid();const doc='{"title":"MCP 🐎","description":"d","fields":{"n":9007199254740993,"dec":0.10,"z":-0,"__proto__":{"x":"constructor"}},"type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["b","a","b"]}';
   const key='mcp%3Ax:i%25d';const args={key,document_json:doc,expected_revision:0,request_id:id};
   const first=await client.callTool({name:'put',arguments:args});assert.equal(first.isError,undefined);assert.equal(first.structuredContent.revision,1);assert.equal(first.structuredContent.replayed,false);
   const replay=await client.callTool({name:'put',arguments:args});assert.equal(replay.structuredContent.replayed,true);
   const conflict=await client.callTool({name:'put',arguments:{...args,request_id:rid()}});assert.equal(conflict.isError,true);assert.equal(conflict.structuredContent.code,'conflict');
   const found=await client.callTool({name:'get',arguments:{key}});assert.equal(found.structuredContent.revision,1);for(const value of ['9007199254740993','0.10','-0','"__proto__"'])assert.ok(found.structuredContent.document_json.includes(value));assert.ok(found.content[0].text.includes(found.structuredContent.document_json));assert.ok(found.content[0].text.includes(key));
   await client.callTool({name:'put',arguments:{key:'mcp%3Ax:second',document_json:document({title:'second'}),expected_revision:0,request_id:rid()}});
   const firstPage=await client.callTool({name:'search',arguments:{query:'',project:'mcp:x',limit:1}});assert.equal(firstPage.structuredContent.items.length,1);assert.equal(firstPage.structuredContent.items[0].key,key);assert.ok(firstPage.structuredContent.cursor);
   const next=await client.callTool({name:'search',arguments:{query:'',project:'mcp:x',limit:1,cursor:firstPage.structuredContent.cursor}});assert.equal(next.structuredContent.items[0].key,'mcp%3Ax:second');assert.equal(next.structuredContent.cursor,null);
  }finally{await client.close();}
 });
 it('maximum escaped ID cursor; unsupported args and protocol methods are explicit',async()=>{
  const client=await connectMcp(f);try{
   const project='\x01'.repeat(256);const encoded='%01'.repeat(256);
   for(const item of ['a','b']){const r=await client.callTool({name:'put',arguments:{key:encoded+':'+item,document_json:document(),expected_revision:0,request_id:rid()}});assert.notEqual(r.isError,true);}
   const page=await client.callTool({name:'search',arguments:{query:'',project,limit:1}});assert.ok(page.structuredContent.cursor);const next=await client.callTool({name:'search',arguments:{query:'',project,limit:1,cursor:page.structuredContent.cursor}});assert.equal(next.structuredContent.items.length,1);
   for(const args of [{key:'mcp:invalid',document_json:{},expected_revision:0,request_id:rid()},{key:'mcp:uuid4',document_json:document(),expected_revision:0,request_id:'0193e8d5-6f5c-4a1b-8c2d-000000000001'},{key:'mcp:large',document_json:document(),expected_revision:2147483648,request_id:rid()}]){const r=await client.callTool({name:'put',arguments:args});assert.equal(r.isError,true);assert.equal(r.structuredContent.code,'bad-envelope');}
  }finally{await client.close();}
  const response=await f.call('/mcp',{jsonrpc:'2.0',id:9,method:'unknown'}, {token:f.tokens.bot,headers:{Accept:'application/json, text/event-stream'}});assert.equal(response.status,200);assert.equal((await response.json()).error.code,-32601);
 });
 it('MCP Bearer-only both cookie names, no-store, unsupported versions and methods',async()=>{
  const initialize={jsonrpc:'2.0',id:1,method:'initialize',params:{protocolVersion:'2025-11-25',capabilities:{},clientInfo:{name:'test',version:'1'}}};
  for(const name of ['haystack-dev','__Host-haystack'])for(const token of [undefined,f.tokens.bot]){const r=await f.call('/mcp',initialize,{token,headers:{Accept:'application/json, text/event-stream',Cookie:name+'='+f.tokens.alice}});assert.equal(r.status,401);assert.equal(r.headers.get('cache-control'),'no-store');}
  const bad=await f.call('/mcp',initialize,{token:f.tokens.bot,headers:{Accept:'application/json, text/event-stream','MCP-Protocol-Version':'1999-01-01'}});assert.equal(bad.status,400);
  for(const method of ['GET','DELETE']){const r=await f.call('/mcp',undefined,{method});assert.equal(r.status,405);assert.equal(r.headers.get('cache-control'),'no-store');}
  const good=await f.call('/mcp',initialize,{token:f.tokens.bot,headers:{Accept:'application/json, text/event-stream'}});assert.equal(good.status,200);assert.equal(good.headers.get('cache-control'),'no-store');assert.equal(good.headers.get('referrer-policy'),'no-referrer');
 });
});

describe('current generated WS invalidations heartbeat and session security',()=>{
 let f;before(async()=>{f=await fixture();});after(async()=>{await f?.stop();});
 it('generated ping echoes finite clock/nonce and HTTP+MCP commits invalidate once, never replay/conflict',async()=>{
  const cookie=await login(f);const live=await open(f,cookie);const client=await connectMcp(f);
  try{
   live.socket.send(binary(api.LiveFrame,new api.LiveFrame('ping',undefined,undefined,'nonce',1.5,undefined)));await waitFor(()=>live.messages.some(x=>x.kind==='pong'));const pong=live.messages.find(x=>x.kind==='pong');assert.equal(pong.nonce,'nonce');assert.equal(pong.clientTs,1.5);assert.ok(pong.serverTs>0);
   const id=rid();assert.equal((await f.put('live:http',document(),0,id)).status,200);await waitFor(()=>live.messages.filter(x=>x.kind==='changed').length===1);assert.equal(live.messages.at(-1).key,'live:http');assert.equal(live.messages.at(-1).revision,1);
   await f.put('live:http',document(),0,id);await f.put('live:http',document(),0,rid());await sleep(100);assert.equal(live.messages.filter(x=>x.kind==='changed').length,1);
   await client.callTool({name:'put',arguments:{key:'live:mcp',document_json:document(),expected_revision:0,request_id:rid()}});await waitFor(()=>live.messages.filter(x=>x.kind==='changed').length===2);
  }finally{await client.close();await close(live.socket);}
 });
 it('foreign origin forbidden, cookie missing/bearer rejected4401, wrong cookie name not fallback',async()=>{
  const rejected=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Origin:'http://evil.test'}});rejected.on('error',()=>{});const response=await new Promise(resolve=>rejected.once('unexpected-response',(_,r)=>{r.resume();resolve(r.statusCode);}));assert.equal(response,403);rejected.terminate();
  for(const headers of [{},{Authorization:'Bearer '+f.tokens.alice},{Cookie:'__Host-haystack='+f.tokens.alice}]){const socket=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Origin:f.base,...headers}});socket.on('error',()=>{});const [code]=await once(socket,'close');assert.equal(code,4401);}
 });
 it('text, malformed UEBA, invalid heartbeats and oversized frames close permanently, no content leak',async()=>{
  const cookie=await login(f);const ping=new api.LiveFrame('ping',undefined,undefined,'nonce',12.5,undefined);
  const valid=binary(api.LiveFrame,ping);const legacy=JSON.stringify(encode(api.LiveFrame,ping));
  const nonfinite=Buffer.from(valid);nonfinite.writeDoubleLE(NaN,nonfinite.length-9);
  for(const [payload,code] of [
   ['{',1003],[JSON.stringify({kind:'ping'}),1003],[legacy,1003],['x'.repeat(1025),1009],
   [Buffer.from('binary'),1007],[Buffer.from(legacy),1007],[valid.slice(0,-1),1007],[Buffer.concat([valid,valid]),1007],
   [binary(api.LiveFrame,new api.LiveFrame('ping',undefined,undefined,undefined,undefined,undefined)),1007],
   [binary(api.LiveFrame,new api.LiveFrame('ping',undefined,undefined,'x'.repeat(65),1,undefined)),1007],
   [nonfinite,1007],[Buffer.alloc(1025),1009]
  ]){
   const live=await open(f,cookie);const closed=once(live.socket,'close');live.socket.send(payload);
   assert.equal((await closed)[0],code);assert.deepEqual(live.messages,[]);
  }
 });
 it('per-token live capacity is8, failed handshakes and closed sockets release it, and overflow is retryable1013 without evicting established sessions',async()=>{
  const cookie=await login(f);const established=[];try{
   for(let i=0;i<16;i++){const failed=await f.call('/api/v1/live',undefined,{method:'GET',headers:{Origin:f.base,Cookie:cookie}});assert.equal(failed.status,426);assert.equal(failed.headers.get('cache-control'),'no-store');}
   for(const extra of [{'Sec-WebSocket-Key':'invalid','Sec-WebSocket-Version':'13'},{'Sec-WebSocket-Key':'dGhlIHNhbXBsZSBub25jZQ==','Sec-WebSocket-Version':'12'}])for(let i=0;i<8;i++){
    const failed=await f.call('/api/v1/live',undefined,{method:'GET',headers:{Host:'127.0.0.1:'+f.port,Origin:f.base,Cookie:cookie,Connection:'Upgrade',Upgrade:'websocket',...extra}});assert.equal(failed.status,400);assert.equal(failed.headers.get('cache-control'),'no-store');
   }
   for(let i=0;i<12;i++){
    const live=await open(f,cookie);live.socket.send(binary(api.LiveFrame,new api.LiveFrame('ping',undefined,undefined,'lifetime-'+i,123,undefined)));
    await waitFor(()=>live.messages.some(value=>value.kind==='pong'&&value.nonce==='lifetime-'+i));await close(live.socket);
   }
   for(let i=0;i<8;i++)established.push(await open(f,cookie));
   const excess=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Origin:f.base,Cookie:cookie}});excess.on('error',()=>{});assert.equal((await once(excess,'close'))[0],1013);
   assert.ok(established.every(live=>live.socket.readyState===WebSocket.OPEN));
  }finally{await Promise.all(established.map(live=>close(live.socket)));}
 });
 it('logout/login session replacement and loaded-token revocation close sockets4401',async()=>{
  const cookie=await login(f);const live=await open(f,cookie);let closed=once(live.socket,'close');await f.call('/api/v1/logout',undefined,{headers:{Origin:f.base,Cookie:cookie}});assert.equal((await closed)[0],4401);
  const secondCookie=await login(f);const second=await open(f,secondCookie);closed=once(second.socket,'close');await f.login({Cookie:secondCookie});assert.equal((await closed)[0],4401);
  const third=await open(f,await login(f));closed=once(third.socket,'close');await f.reload(auth=>{auth.users=auth.users.filter(u=>u.id!=='alice');});await f.put('live:after-revocation');assert.equal((await closed)[0],4401);assert.equal(third.messages.filter(x=>x.kind==='changed').length,0);
 });
});

describe('mixed HTTP authority cookies',()=>{
 let f;before(async()=>{f=await fixture({cookieSecure:true});f.config.auth.allowedOrigins.push(`http://haystack.test:${f.port}`,'https://haystack.test:8445');f.config.auth.insecureHttpOrigins=[`http://haystack.test:${f.port}`];await f.save();});after(async()=>{await f?.stop();});
 it('exact opted-in authority alone selects plain cookie, other authorities remain Secure',async()=>{
  for(const [host,origin,name,secure] of [[`haystack.test:${f.port}`,`http://haystack.test:${f.port}`,'haystack-dev',false],['haystack.test:8445','https://haystack.test:8445','__Host-haystack',true]]){
   const response=await f.login({Host:host,Origin:origin,'X-Forwarded-Proto':secure?'http':'https'});assert.equal(response.status,200);const cookie=response.headers.get('set-cookie');assert.ok(cookie.startsWith(name+'='));assert.equal(cookie.includes('; Secure'),secure);
   const who=await f.call('/api/v1/whoami',undefined,{method:'GET',headers:{Host:host,Origin:origin,Cookie:cookie.split(';')[0]}});assert.equal(who.status,200);assert.ok(who.headers.get('set-cookie').startsWith(name+'='));
   const wrongName=name==='haystack-dev'?'__Host-haystack':'haystack-dev';const wrong=await f.call('/api/v1/whoami',undefined,{method:'GET',headers:{Host:host,Origin:origin,Cookie:wrongName+'='+f.tokens.alice}});assert.equal(wrong.status,401);
  }
 });
 it('mixed-authority live sessions select only the current cookie and reject cross-authority Origin',async()=>{
  for(const [host,origin,name,other] of [[`haystack.test:${f.port}`,`http://haystack.test:${f.port}`,'haystack-dev','__Host-haystack'],['haystack.test:8445','https://haystack.test:8445','__Host-haystack','haystack-dev']]){
   const cookie=(await f.login({Host:host,Origin:origin})).headers.get('set-cookie').split(';')[0]+'; '+other+'=not-the-session';const live=await open(f,cookie,{Host:host,Origin:origin});const pong=once(live.socket,'message');live.socket.send(binary(api.LiveFrame,new api.LiveFrame('ping',undefined,undefined,'mixed',123,undefined)));assert.equal(liveMessage(...await pong).nonce,'mixed');
   const closed=once(live.socket,'close');const logout=await f.call('/api/v1/logout',undefined,{headers:{Host:host,Origin:origin,Cookie:cookie}});assert.equal(logout.status,200);assert.equal((await closed)[0],4401);
   const wrong=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Host:host,Origin:origin,Cookie:other+'='+f.tokens.alice}});wrong.on('error',()=>{});assert.equal((await once(wrong,'close'))[0],4401);
  }
  const cross=new WebSocket(f.base.replace('http:','ws:')+'/api/v1/live',{headers:{Host:`haystack.test:${f.port}`,Origin:'https://haystack.test:8445',Cookie:'haystack-dev='+f.tokens.alice}});cross.on('error',()=>{});assert.equal(await new Promise(resolve=>cross.once('unexpected-response',(_,response)=>{response.resume();resolve(response.statusCode);})),403);cross.terminate();
 });
 it('allowed but mismatched Origin/Host cannot read or log in; absent opt-in cannot downgrade',async()=>{
  for(const [host,origin] of [[`haystack.test:${f.port}`,'https://haystack.test:8445'],['haystack.test:8445',`http://haystack.test:${f.port}`]]){const r=await f.call('/api/v1/whoami',undefined,{method:'GET',token:f.tokens.alice,headers:{Host:host,Origin:origin}});assert.equal(r.status,403);}
  await f.reload(auth=>{auth.insecureHttpOrigins=[];});const response=await f.login({Host:`haystack.test:${f.port}`,Origin:`http://haystack.test:${f.port}`,'X-Forwarded-Proto':'http'});assert.equal(response.status,200);assert.ok(response.headers.get('set-cookie').startsWith('__Host-haystack='));assert.ok(response.headers.get('set-cookie').includes('Secure'));
 });
});
