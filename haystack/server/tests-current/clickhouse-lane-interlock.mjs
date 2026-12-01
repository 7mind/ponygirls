// The safety interlock of the ClickHouse lane: the fixture accepts only the server whose URL the runner's marker file
// names, and a refused server is sent nothing. Needs no ClickHouse: the servers here are a listener that counts what
// reaches it. haystack/scripts/test-current.sh runs this before the suite on that lane; it is not a case of the suite.
import assert from 'node:assert/strict';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import {mkdtemp,mkdir,rm,writeFile} from 'node:fs/promises';
import {Marker,ownedServer} from './clickhouse-lane.mjs';
import {fixture,storageLane} from './fixture.mjs';

const outside=/^refused: not inside the owned ClickHouse fixture/u;
const foreign=/^refused: CLICKHOUSE_TEST_URL does not name the fixture's own server$/u;
const refuses=(promise,reason)=>assert.rejects(promise,error=>{assert.match(error.message,reason);return true;});

assert.deepEqual([undefined,'postgresql','clickhouse'].map(storageLane),['postgresql','postgresql','clickhouse']);
for(const unknown of ['','ClickHouse','memory'])assert.throws(()=>storageLane(unknown),/HAYSTACK_TEST_STORAGE must be postgresql or clickhouse/u);

let requests=0;
const listener=http.createServer((_request,response)=>{requests+=1;response.end('1\n');});
await new Promise(resolve=>listener.listen(0,'127.0.0.1',resolve));
const root=await mkdtemp(path.join(os.tmpdir(),'haystack-clickhouse-interlock-'));
// The variables the lane reads, as this process had them: restored at the end.
const names=['HAYSTACK_TEST_STORAGE','CLICKHOUSE_TEST_URL','CLICKHOUSE_TEST_USER','CLICKHOUSE_TEST_PASSWORD_FILE','PONYGIRLS_OWNED_CLICKHOUSE_ROOT'];
const before=names.map(name=>[name,process.env[name]]);
try{
  const url=`http://127.0.0.1:${listener.address().port}`;
  const marker=path.join(root,'.owned-test-only');
  const named={CLICKHOUSE_TEST_URL:url,CLICKHOUSE_TEST_USER:'default'};
  const inside={...named,PONYGIRLS_OWNED_CLICKHOUSE_ROOT:root};
  // What the whole fixture does with the same environment: it refuses before it creates or asks anything.
  const started=async environment=>{
    for(const name of names)delete process.env[name];
    Object.assign(process.env,{HAYSTACK_TEST_STORAGE:'clickhouse',...environment});
    const server=await fixture({},async()=>{},{serverCommand:'/nonexistent/refused-before-any-start'});
    await server.stop();
  };
  const refused=async(environment,reason)=>{await refuses(ownedServer(environment),reason);await refuses(started(environment),reason);};

  await refuses(ownedServer({CLICKHOUSE_TEST_USER:'default',PONYGIRLS_OWNED_CLICKHOUSE_ROOT:root}),/^CLICKHOUSE_TEST_URL required/u);
  await refused(named,outside);
  await refused(inside,foreign);
  await mkdir(marker);
  await refused(inside,foreign);
  await rm(marker,{recursive:true});
  for(const content of [`${Marker} http://127.0.0.1:1\n`,`ponygirls-owned-test-v1 ${url}\n`,`${Marker} ${url}/\n`,`${Marker}\n`,'']){
    await writeFile(marker,content);
    await refused(inside,foreign);
  }
  await writeFile(marker,`${Marker} ${url}\n`);
  await refuses(ownedServer({...inside,CLICKHOUSE_TEST_USER:undefined}),/^CLICKHOUSE_TEST_USER required/u);
  await refuses(ownedServer({...inside,CLICKHOUSE_TEST_PASSWORD_FILE:'relative/password'}),/^CLICKHOUSE_TEST_PASSWORD_FILE must be an absolute path$/u);
  assert.deepEqual(await ownedServer(inside),{url,user:'default'});
  assert.deepEqual(await ownedServer({...inside,CLICKHOUSE_TEST_PASSWORD_FILE:'/owned/password'}),{url,user:'default',passwordFile:'/owned/password'});
  assert.equal(requests,0,'a refused server, and a server that was only named, must receive no request');
}finally{
  for(const [name,value] of before){if(value===undefined)delete process.env[name];else process.env[name]=value;}
  await rm(root,{recursive:true,force:true});
  await new Promise(resolve=>listener.close(resolve));
}
console.log("clickhouse lane interlock: only the server the runner's marker names is accepted, and a refused one is sent nothing");
