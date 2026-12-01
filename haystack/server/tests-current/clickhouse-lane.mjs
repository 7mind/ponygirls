// The transport suite's lane on ClickHouse: the server the runner owns (nix/tests/with-owned-clickhouse.py) and, on it,
// a database of its own for each server a test starts. Nothing here starts, stops or configures a ClickHouse server.
import path from 'node:path';
import {readFile,stat} from 'node:fs/promises';

/** What the runner's marker file says before the URL of its server (MARKER of nix/tests/with-owned-clickhouse.py). */
export const Marker='ponygirls-owned-clickhouse-test-v1';
const Runner='run haystack/scripts/test-current.sh with HAYSTACK_TEST_STORAGE=clickhouse';
const StatementMs=10000;
// The names the fixture generates (haystack_current_<hex>): nothing else is ever put into a statement.
const DatabaseName=/^[a-z][a-z0-9_]{0,62}$/u;

/** The ClickHouse server the runner owns, from the runner's environment, or the refusal. As OwnedServer of the Scala
  * suites: only the server whose URL the fixture's marker file names is accepted, and no server is asked here. */
export async function ownedServer(environment){
  const url=environment.CLICKHOUSE_TEST_URL;
  if(!url)throw new Error(`CLICKHOUSE_TEST_URL required; ${Runner}`);
  const root=environment.PONYGIRLS_OWNED_CLICKHOUSE_ROOT;
  if(!root)throw new Error(`refused: not inside the owned ClickHouse fixture; ${Runner}`);
  const marker=path.join(root,'.owned-test-only');
  const regular=await stat(marker).then(entry=>entry.isFile(),()=>false);
  if(!regular||(await readFile(marker,'utf8')).trim()!==`${Marker} ${url}`)throw new Error("refused: CLICKHOUSE_TEST_URL does not name the fixture's own server");
  const user=environment.CLICKHOUSE_TEST_USER;
  if(!user)throw new Error(`CLICKHOUSE_TEST_USER required; ${Runner}`);
  // Only the container of the development runner has a password; the file is named to the server, never read into a log.
  const passwordFile=environment.CLICKHOUSE_TEST_PASSWORD_FILE;
  if(passwordFile!==undefined&&!path.isAbsolute(passwordFile))throw new Error('CLICKHOUSE_TEST_PASSWORD_FILE must be an absolute path');
  return {url,user,...(passwordFile===undefined?{}:{passwordFile})};
}

/** One statement of the fixture's own, as the owned server's user. A refusal names the status and the server's
  * exception code only: the server's text can repeat the statement. */
async function statement(server,text){
  const headers={'X-ClickHouse-User':server.user};
  if(server.passwordFile)headers['X-ClickHouse-Key']=(await readFile(server.passwordFile,'utf8')).trim();
  const response=await fetch(server.url+'/',{method:'POST',headers,body:text,signal:AbortSignal.timeout(StatementMs)});
  await response.arrayBuffer();
  if(!response.ok)throw new Error(`the owned ClickHouse server refused a fixture statement: HTTP ${response.status}, exception code ${response.headers.get('x-clickhouse-exception-code')}`);
}

/** A new database `name` on the owned server: the section `clickhouse` of a configuration that names it, and its
  * removal with everything in it. The engine makes tables, never a database, so a server under test needs it made. */
export async function createDatabase(server,name){
  if(!DatabaseName.test(name))throw new Error('invalid fixture database name');
  await statement(server,`CREATE DATABASE ${name}`);
  return {section:{url:server.url,database:name,user:server.user,...(server.passwordFile?{passwordFile:server.passwordFile}:{})},drop:()=>statement(server,`DROP DATABASE ${name} SYNC`)};
}
