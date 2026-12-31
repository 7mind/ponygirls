// `haystack-server migrate-store` as the executable under test runs it (the static ELF in the check
// haystack-migrate-store-native): a server on PostgreSQL takes a few writes through HTTP and is stopped, the command
// carries its store into an empty ClickHouse database and retires the PostgreSQL store, and a server on that database
// answers the same reads and the same retried writes; `revert-store` then leaves the ClickHouse store and takes the
// PostgreSQL store back. Both stores are the runner's own: the PostgreSQL database of the owned fixture
// (nix/tests/with-owned-postgres.py, or the cluster haystack/scripts/test-migrate-store-native.sh makes) and a database
// of this run on the owned ClickHouse server (nix/tests/with-owned-clickhouse.py). Not a file of the transport suite:
// its name does not match that suite's pattern, and its runner is its own.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createHash,randomBytes} from 'node:crypto';
import {mkdtemp,readFile,rm,writeFile} from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import {createDatabase,ownedServer} from './clickhouse-lane.mjs';
import {api,document,encode,freePort,rid,root,requestBody,projected,UEBA_MEDIA_TYPE} from './fixture.mjs';

const command=(process.env.HAYSTACK_SERVER_COMMAND??'').split(' ').filter(part=>part!=='');
const ReadyMs=30000;
const CommandMs=120000;
const required=name=>{const value=process.env[name];assert.ok(value,`${name} required: run haystack/scripts/test-migrate-store-native.sh`);return value;};

/** The JDK's warning, four lines, when a lazy value of a library compiled by an earlier Scala 3 first reaches
  * `sun.misc.Unsafe` through `scala.runtime.LazyVals$`: here distage, which builds the module of the selected store at
  * every command that opens one. The lines of `KnownJvmNotices` (server/src/test/scala/haystack/auth/MainFixtures.scala),
  * matched whole. */
const JdkLazyValsWarning=[
  /^WARNING: A terminally deprecated method in sun\.misc\.Unsafe has been called$/,
  /^WARNING: sun\.misc\.Unsafe::objectFieldOffset has been called by scala\.runtime\.LazyVals\$ \(file:[^)]+\)$/,
  /^WARNING: Please consider reporting this to the maintainers of class scala\.runtime\.LazyVals\$$/,
  /^WARNING: sun\.misc\.Unsafe::objectFieldOffset will be removed in a future release$/];
/** What is no line of the service's on the executable's standard error: what its logging facade says when the
  * PostgreSQL pool first asks it for a logger, and that warning of the JDK. */
const notice=line=>line.startsWith('SLF4J: ')||JdkLazyValsWarning.some(pattern=>pattern.test(line));
/** The executable with these arguments, to its end: the exit code and what it wrote, standard error line by line
  * without those notices. */
function run(...args){
  return new Promise((resolve,reject)=>{
    const child=spawn(command[0],[...command.slice(1),...args],{stdio:['ignore','pipe','pipe']});
    let stdout='',stderr='';
    child.stdout.on('data',chunk=>{stdout+=chunk;});child.stderr.on('data',chunk=>{stderr+=chunk;});
    const timer=setTimeout(()=>{child.kill('SIGKILL');reject(new Error(`${args[0]} did not end within ${CommandMs} ms`));},CommandMs);
    child.on('error',error=>{clearTimeout(timer);reject(error);});
    child.on('exit',code=>{clearTimeout(timer);resolve({code,stdout,stderr:stderr.split('\n').filter(line=>line!==''&&!notice(line))});});
  });
}
/** A serving process on the configuration, ready; stopped as a supervisor stops it when the body has ended. */
async function serving(configPath,body){
  const child=spawn(command[0],[...command.slice(1),'serve',configPath],{stdio:['ignore','pipe','pipe']});
  let stdout='',stderr='';
  child.stdout.on('data',chunk=>{stdout+=chunk;});child.stderr.on('data',chunk=>{stderr+=chunk;});
  const ended=new Promise(resolve=>child.on('exit',code=>resolve(code)));
  try{
    const deadline=Date.now()+ReadyMs;
    while(!stdout.split('\n').includes('haystack: ready')){
      if(child.exitCode!==null)assert.fail(`the server ended before it was ready (exit ${child.exitCode}): ${stderr}`);
      if(Date.now()>deadline)assert.fail(`the server was not ready within ${ReadyMs} ms: ${stderr}`);
      await new Promise(resolve=>setTimeout(resolve,50));
    }
    const result=await body();
    child.kill('SIGTERM');
    assert.equal(await ended,0,stderr);
    return result;
  }finally{if(child.exitCode===null)child.kill('SIGKILL');}
}

test('migrate-store carries a store a server on PostgreSQL filled into an empty ClickHouse database: its lines, exit 0, the PostgreSQL store retired (serve and migrate end with the line that names the ClickHouse store, check-config exits 0), and a server on ClickHouse answers the same reads and the same retried writes; a second run does nothing; revert-store leaves the ClickHouse store, which no server starts on any more, and the server on PostgreSQL answers as before the migration',{timeout:300000},async()=>{
  assert.ok(command.length>0,'HAYSTACK_SERVER_COMMAND required');
  const clickhouse=await ownedServer(process.env);
  const database='haystack_current_'+randomBytes(8).toString('hex');
  await createDatabase(clickhouse,database);
  const dir=await mkdtemp(path.join(os.tmpdir(),'haystack-migrate-store-'));
  try{
    const tokens={alice:randomBytes(32).toString('base64url'),bot:randomBytes(32).toString('base64url')};
    for(const [name,token] of Object.entries(tokens))await writeFile(path.join(dir,name+'.sha'),createHash('sha256').update(token,'ascii').digest('hex')+'\n',{mode:0o600});
    const ports={postgresql:await freePort(),clickhouse:await freePort()};
    const example=JSON.parse(await readFile(path.join(root,'haystack/docs/scala-config.example.json'),'utf8'));
    /** One configuration for both stores, as the command needs it; `storage` selects the store of a server. */
    const configuration=async(storage)=>{
      const port=ports[storage],config=structuredClone(example);
      Object.assign(config,{listenPort:port,webRoot:null,storage});
      Object.assign(config.auth,{cookieSecure:false,allowedHosts:['127.0.0.1'],allowedOrigins:[`http://127.0.0.1:${port}`],insecureHttpOrigins:[],rateLimit:null,users:[
        {id:'alice',type:'human',displayName:'Alice',enabled:true,tokens:[{id:'browser',hashFile:path.join(dir,'alice.sha')}]},
        {id:'bot',type:'agent',displayName:'Bot',enabled:true,tokens:[{id:'default',hashFile:path.join(dir,'bot.sha')}]}]});
      Object.assign(config.database,{jdbcUrl:required('HAYSTACK_TEST_JDBC'),user:required('HAYSTACK_TEST_DB_USER'),passwordFile:required('HAYSTACK_TEST_DB_PASSWORD_FILE')});
      config.clickhouse={url:clickhouse.url,database,user:clickhouse.user,...(clickhouse.passwordFile===undefined?{}:{passwordFile:clickhouse.passwordFile})};
      Object.assign(config.retrieval,{approvedFieldPrefixes:['']});
      const file=path.join(dir,storage+'.json');
      await writeFile(file,JSON.stringify(config),{mode:0o600});
      return file;
    };
    const onPostgres=await configuration('postgresql'),onClickHouse=await configuration('clickhouse');
    const call=async(storage,route,value,token)=>{
      const response=await fetch(`http://127.0.0.1:${ports[storage]}${route}`,{method:'POST',headers:{Accept:UEBA_MEDIA_TYPE,'Content-Type':UEBA_MEDIA_TYPE,Authorization:'Bearer '+token},body:requestBody(route,value),signal:AbortSignal.timeout(30000)});
      return {status:response.status,body:await projected(response,route).json()};
    };
    const put=(key,title,expected)=>encode(api.PutRequest,new api.PutRequest(key,new api.DocumentPayload(document({title})),expected,rid()));
    const writes=[[put('native:a','first',0),tokens.alice],[put('native:a','second',1),tokens.bot],[put('native:b','other',0),tokens.bot],[put('native:a','stale',0),tokens.alice]];
    const reads=[['/api/v1/get',encode(api.GetRequest,new api.GetRequest('native:a',undefined))],['/api/v1/get',encode(api.GetRequest,new api.GetRequest('native:a',1))],
      ['/api/v1/get',encode(api.GetRequest,new api.GetRequest('native:b',undefined))],['/api/v1/history',encode(api.HistoryRequest,new api.HistoryRequest('native:a'))]];

    assert.deepEqual(await run('migrate',onPostgres),{code:0,stdout:'',stderr:[]});
    const before=await serving(onPostgres,async()=>{
      const answered=[];
      for(const [body,token] of writes)answered.push(await call('postgresql','/api/v1/put',body,token));
      assert.deepEqual(answered.map(answer=>answer.status),[200,200,200,409]);
      const read=[];
      for(const [route,body] of reads)read.push(await call('postgresql',route,body,tokens.alice));
      assert.deepEqual(read.map(answer=>answer.status),[200,200,200,200]);
      return {answered,read};
    });
    // The server is stopped. The file may select either store: the command reads both sections.
    const counts='revisions=3 writes=4 fingerprints=2 sessions=0 tokens=0 imperative-users=0 enrollments=0 preferences=0 identities=0';
    assert.deepEqual(await run('migrate-store',onPostgres),{code:0,stdout:'',stderr:[`source ${counts}`,'target begun','copy kind=revisions piece=1 records=3','copy kind=writes piece=2 records=4',
      'copy kind=accounts piece=3 records=2','copy kind=accounts piece=4 records=0','copy kind=accounts piece=5 records=0','copy kind=accounts piece=6 records=0','copy kind=accounts piece=7 records=0',
      'copy kind=accounts piece=8 records=0','copy kind=accounts piece=9 records=0',`verify content ${counts}`,'verify answers items=2 revisions=3','verify source unchanged','retire source',
      'complete pieces=9'].map(line=>'haystack migrate-store '+line)});
    // No server starts on PostgreSQL any more: one line, which names the ClickHouse store and the time; check-config judges the file alone.
    const quoted=text=>text.replace(/[.*+?^${}()|[\]\\]/g,'\\$&');
    const retired=new RegExp('^haystack failure stage=migrate code=config error=Fault message="the store was migrated to '+quoted(`${clickhouse.url}/${database}`)+
      ' at \\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z and retired: start the server on that store, or go back with revert-store"$');
    for(const start of ['migrate','serve']){
      const refused=await run(start,onPostgres);
      assert.deepEqual({code:refused.code,stdout:refused.stdout,lines:refused.stderr.length},{code:1,stdout:'',lines:1},refused.stderr.join(' | '));
      assert.match(refused.stderr[0],retired);
    }
    assert.deepEqual(await run('check-config',onPostgres),{code:0,stdout:'',stderr:[]});
    await serving(onClickHouse,async()=>{
      for(const [index,[route,body]] of reads.entries())assert.deepEqual(await call('clickhouse',route,body,tokens.bot),before.read[index],route);
      // Each write again under its request id: the recorded outcome, a replay where it had committed.
      for(const [index,[body,token]] of writes.entries()){
        const again=await call('clickhouse','/api/v1/put',body,token),first=before.answered[index];
        assert.equal(again.status,first.status);
        assert.deepEqual(again.body,first.status===200?{...first.body,replayed:true}:first.body);
      }
      assert.equal((await call('clickhouse','/api/v1/put',put('native:a','third',2),tokens.alice)).status,200);
    });
    assert.deepEqual(await run('migrate-store',onClickHouse),{code:1,stdout:'',
      stderr:['haystack failure stage=target code=target-complete error=StoreMigrationRefused message="the target holds a completed migration: nothing was done"']});
    // Going back: the ClickHouse store is left, then the PostgreSQL store is taken back; nothing is carried.
    assert.deepEqual(await run('revert-store',onClickHouse),{code:0,stdout:'',stderr:['source retired','target retired',
      'source restored: it starts again as it was when it was migrated, nothing written to the target since is carried back, and the target is to be emptied before a new migration'].map(line=>'haystack revert-store '+line)});
    for(const start of ['migrate','serve']){
      const refused=await run(start,onClickHouse);
      assert.deepEqual({code:refused.code,stdout:refused.stdout,lines:refused.stderr.length},{code:1,stdout:'',lines:1},refused.stderr.join(' | '));
      assert.match(refused.stderr[0],/^haystack failure stage=migrate code=config error=Fault message="the store was left for the store it was migrated from, postgresql\/\d+\/\d+\/\d+, which is served again: empty this store before a new migration"$/);
    }
    await serving(onPostgres,async()=>{
      for(const [index,[route,body]] of reads.entries())assert.deepEqual(await call('postgresql',route,body,tokens.bot),before.read[index],route);
      // The revision that ClickHouse was given since the migration is not here: the next one is still the third.
      assert.equal((await call('postgresql','/api/v1/put',put('native:a','third on PostgreSQL',2),tokens.alice)).status,200);
    });
    // A new migration needs an empty target, and the store that was left is told as what it is.
    assert.deepEqual(await run('migrate-store',onPostgres),{code:1,stdout:'',
      stderr:['haystack failure stage=target code=target-retired error=StoreMigrationRefused message="the target was left for the store it was migrated from and takes no migration: if that store is still retired, finish going back with revert-store; empty the target store before a new migration"']});
  }finally{await rm(dir,{recursive:true,force:true});}
});
