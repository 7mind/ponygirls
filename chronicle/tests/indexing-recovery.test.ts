import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { createServer as netServer, type ListenOptions, type Server } from 'node:net';
import { access, mkdtemp, open, readFile, writeFile, rm } from 'node:fs/promises';
import { constants, createWriteStream } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawn, spawnSync, type ChildProcess } from 'node:child_process';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import WebSocket from 'ws';
import * as A from '../generated/typescript/chronicle/api/index.js';
import { BaboonCodecContext, encodeUeba, UEBA_MEDIA_TYPE } from '../generated/typescript/BaboonSharedRuntime.js';
import { readReply } from '../collector/src/requests.js';

const context = BaboonCodecContext.Default;
const fixtureDatabasePassword = 'chronicle-test-password';
const guardMs = 90_000;
const shutdownGraceMs = 40_000;
const pause = (ms: number) => new Promise<void>(done => setTimeout(done, ms));
function record(value: unknown): Record<string, unknown> {
  assert.ok(typeof value === 'object' && value !== null && !Array.isArray(value));
  return value as Record<string, unknown>;
}
function run(executable: string, args: string[], input: string | undefined): string {
  const result = spawnSync(executable, args, { input, encoding: 'utf8', timeout: guardMs, env: { ...process.env, PGPASSWORD: fixtureDatabasePassword } });
  assert.equal(result.status, 0, `${executable} failed: ${result.stderr}`);
  return result.stdout;
}
// PostgreSQL and the native server bind their loopback ports seconds after the numbers are chosen, the server again at
// its restart. So the numbers are taken as nix/tests/with-owned-clickhouse.py takes its own (free_port there): outside
// the kernel's range of automatic ports as read now (a number that port 0 gave and that was released is any other
// socket's by then: "Address already in use"), held until the test ends by a socket on the abstract Unix name
// portHold+number, bound once on 127.0.0.1, never the kernel's own choice (port 0). The name is that fixture's, on
// purpose: a number has one name, so the two fixtures never hand out the same one. The one bind is not that fixture's:
// Node sets SO_REUSEADDR on it, so it shows only that a listen on 127.0.0.1 succeeds for such a socket at that moment.
// A number on which nothing is left but an earlier server's closed connections (TIME_WAIT) is passed over where that
// server had bound without SO_REUSEADDR, and taken where it had bound with it; whether PostgreSQL or the native server
// can then bind such a number is their own way of binding, which the probe does not show.
const portRangeFile = '/proc/sys/net/ipv4/ip_local_port_range';
const portBand = { start: 20_000, stop: 30_000 }, portsEnd = 65_536;
const portHold = 'ponygirls-owned-clickhouse-port-';
const heldPorts = new Map<number, Server>();
const listening = (server: Server, where: ListenOptions) => new Promise<NodeJS.ErrnoException | undefined>(done => {
  server.once('error', done); server.listen(where, () => done(undefined));
});
const closed = (server: Server) => new Promise<void>(done => server.close(() => done()));
async function automaticPorts(): Promise<[number, number]> {
  let found: string;
  try { found = await readFile(portRangeFile, 'utf8'); } catch (failure) { throw new Error(`the kernel's range of automatic ports cannot be read: ${failure}`); }
  const fields = found.trim().split(/\s+/); const [first, last] = fields.map(Number);
  assert.ok(fields.length === 2 && fields.every(field => /^[0-9]{1,5}$/.test(field)) && 1 <= first && first <= last && last < portsEnd,
    `the kernel's range of automatic ports cannot be read: ${portRangeFile} holds ${JSON.stringify(found.slice(0, 64))}, not two decimal numbers "first last" with 1 <= first <= last <= ${portsEnd - 1}`);
  return [first, last];
}
async function port(): Promise<number> {
  const [first, last] = await automaticPorts();
  const numbers = (from: number, end: number) => Array.from({ length: Math.max(0, end - from) }, (_, index) => from + index);
  const rooms = [numbers(portBand.start, portBand.stop).filter(number => number < first || number > last), numbers(Math.max(last + 1, portBand.stop), portsEnd)];
  const taken = rooms[0].length + rooms[1].length; let elsewhere = 0, refused = 0, reason = '';
  for (const room of rooms) {
    for (let left = room.length; left > 0; left--) {
      const at = Math.floor(Math.random() * left); const number = room[at]; room[at] = room[left - 1];
      if (heldPorts.has(number)) continue;
      const hold = netServer(); const held = await listening(hold, { path: `\0${portHold}${number}` });
      if (held !== undefined) { if (held.code !== 'EADDRINUSE') throw held; elsewhere++; continue; }
      const probe = netServer(); const bound = await listening(probe, { host: '127.0.0.1', port: number });
      if (bound !== undefined) { await closed(hold); refused++; reason = bound.message; continue; }
      await closed(probe); heldPorts.set(number, hold.unref()); return number;
    }
  }
  throw new Error(`no loopback port for the test: the kernel hands out ${first}..${last} by itself (${portRangeFile}), and of the ${taken} numbers the test takes `
    + `(${portBand.start}..${portBand.stop - 1} outside that range, then those above both) none is left: ${heldPorts.size} are this test's, ${elsewhere} held by other fixtures, `
    + `${refused} refused by a bind on 127.0.0.1${refused > 0 ? ` (the last: ${reason})` : ''}`);
}
async function eventually<T>(read: () => Promise<T>, accept: (value: T) => boolean): Promise<T> {
  const end = Date.now() + guardMs;
  while (Date.now() < end) { const value = await read(); if (accept(value)) return value; await pause(100); }
  throw new Error('native acceptance observation deadline exceeded');
}
async function stop(child: ChildProcess): Promise<void> {
  if (child.exitCode !== null || child.signalCode !== null) return;
  let forced = false;
  await new Promise<void>(done => {
    const timer = setTimeout(() => { forced = true; child.kill('SIGKILL'); }, shutdownGraceMs);
    child.once('exit', () => { clearTimeout(timer); done(); }); child.kill('SIGTERM');
  });
  assert.equal(forced, false, 'owned native process required SIGKILL');
}
class Rpc {
  private readonly pending = new Map<string, { resolve: (value: A.Result) => void; reject: (error: Error) => void; timer: NodeJS.Timeout }>();
  constructor(readonly socket: WebSocket) {
    socket.on('message', data => {
      const envelope = A.ServerEnvelope_JsonCodec.instance.decode(context, JSON.parse(data.toString()));
      if (envelope.result instanceof A.Result_Ping) { this.send(envelope.requestId, new A.Operation_Pong(envelope.result.nonce)); return; }
      const pending = this.pending.get(envelope.requestId);
      if (pending !== undefined) { clearTimeout(pending.timer); this.pending.delete(envelope.requestId); pending.resolve(envelope.result); }
    });
    socket.on('close', () => {
      for (const item of this.pending.values()) { clearTimeout(item.timer); item.reject(new Error('owned RPC socket closed')); }
      this.pending.clear();
    });
  }
  private send(id: string, operation: A.Operation): void {
    this.socket.send(JSON.stringify(A.ClientEnvelope_JsonCodec.instance.encode(context, new A.ClientEnvelope(id, operation))));
  }
  call(operation: A.Operation): Promise<A.Result> {
    const id = randomUUID();
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { this.pending.delete(id); reject(new Error('RPC deadline')); }, 15_000);
      this.pending.set(id, { resolve, reject, timer }); this.send(id, operation);
    });
  }
  async close(): Promise<void> {
    if (this.socket.readyState === WebSocket.CLOSED) return;
    await new Promise<void>(done => {
      const timer = setTimeout(() => this.socket.terminate(), 5_000);
      this.socket.once('close', () => { clearTimeout(timer); done(); }); this.socket.close();
    });
  }
  static async connect(base: string, cookie: string): Promise<Rpc> {
    const socket = new WebSocket(base.replace('http:', 'ws:') + '/api/ws', { headers: { Origin: base, Cookie: cookie }, handshakeTimeout: 15_000 });
    const client = new Rpc(socket);
    await new Promise<void>((done, fail) => { socket.once('open', done); socket.once('error', fail); });
    assert.ok(await client.call(new A.Operation_Hello([A.ClientEnvelope.BaboonDomainVersion])) instanceof A.Result_Hello);
    return client;
  }
}
function snapshot(name: string, count: number): A.IngestRequest {
  const messages = Array.from({ length: count }, (_, index) => new A.Message(`${name}-${index}`, undefined, 'user', `${name}-${index} synthetic source 😀`, undefined, index));
  const content = messages.map(message => JSON.stringify({ id: message.id, text: message.text })).join('\n') + '\n';
  const digest = createHash('sha256').update(content).digest('hex');
  return new A.IngestRequest(randomUUID(), new A.SourceIdentity('native-recovery', 'synthetic-root', A.SourceFormat.Pi, name, undefined), 0, digest, A.Completion.Closed, true,
    new A.Metadata(name, undefined, undefined, undefined, undefined, undefined, 'native-recovery-fixture', undefined, undefined, undefined, []), messages, [new A.RawFile('session.jsonl', digest, content)]);
}

// Behavioral-Active Effectual Good-Communication: actual ELF, owned PostgreSQL, controlled loopback provider; not semantic-quality evidence.
test('native annotation budgets survive claims/restart and owner retry retains checkpoint history', { timeout: 360_000 }, async t => {
  const parsed: unknown = JSON.parse(process.env.CHRONICLE_SERVER_COMMAND ?? 'null');
  assert.ok(Array.isArray(parsed) && parsed.length > 0 && parsed.every(value => typeof value === 'string'), 'CHRONICLE_SERVER_COMMAND must name an actual ELF as a JSON command array');
  const command = parsed as string[];
  await access(command[0], constants.X_OK);
  const executable = await open(command[0], 'r');
  try { const magic = Buffer.alloc(4); await executable.read(magic, 0, 4, 0); assert.equal(magic.toString('hex'), '7f454c46', 'native acceptance requires an ELF, never a JVM/script fallback'); } finally { await executable.close(); }
  const pg = process.env.PG_BIN; assert.ok(pg !== undefined, 'PG_BIN is required; no database skips');
  await access(join(pg, 'psql'), constants.X_OK);
  const directory = await mkdtemp(join(tmpdir(), 'chronicle-native-recovery-'));
  const db = join(directory, 'postgres'); const dbPort = await port(); const base = `http://127.0.0.1:${await port()}`;
  console.error(`indexing-recovery: ports ${[...heldPorts.keys()].join(' ')} on 127.0.0.1 (PostgreSQL's, then the native server's), held by this test, outside the kernel's automatic ports ${(await automaticPorts()).join('..')}`);
  const annotations = new Map<string, number>(); const embeddings = new Map<string, number>(); const inputHashes = new Map<string, string>();
  const audit: { source: string; call: number; status: number; outcome: string }[] = [];
  let rejected = 0, accepted = 0, outage = 0, persistentCalls = 0, repair = false, fixtureFailure: unknown;
  const model = createServer(async (request, response) => {
    try {
      let body = ''; for await (const chunk of request) { body += chunk.toString(); assert.ok(body.length <= 1_048_576); }
      const payload = record(JSON.parse(body)); response.setHeader('Content-Type', 'application/json');
      if (request.url === '/embeddings') {
        assert.ok(Array.isArray(payload.input)); assert.equal('dimensions' in payload, false);
        const data = payload.input.map((text: unknown, index: number) => { assert.equal(typeof text, 'string'); const key = String(text); embeddings.set(key, (embeddings.get(key) ?? 0) + 1); return { index, embedding: [1, 2, 3] }; });
        response.end(JSON.stringify({ data })); return;
      }
      assert.equal(request.url, '/chat/completions'); assert.equal(payload.max_tokens, 65536);
      assert.equal(record(payload.chat_template_kwargs).reasoning_effort, 'max');
      assert.ok(Array.isArray(payload.messages));
      const sourceContent = String(record(payload.messages[1]).content); const source = record(JSON.parse(sourceContent));
      assert.ok(Array.isArray(source.fragments) && source.fragments.length > 0);
      const fragments = source.fragments.map(record); const firstId = String(fragments[0].messageId);
      const inputHash = createHash('sha256').update(sourceContent).digest('hex');
      if (inputHashes.has(firstId)) assert.equal(inputHash, inputHashes.get(firstId), 'retry must retain the complete source/carry input'); else inputHashes.set(firstId, inputHash);
      const calls = (annotations.get(firstId) ?? 0) + 1; annotations.set(firstId, calls);
      const persistent = firstId.startsWith('persistent-');
      if (persistent) persistentCalls++;
      if (firstId === 'long-192' && calls === 1) { outage++; audit.push({ source: firstId, call: calls, status: 503, outcome: 'controlled-outage' }); response.statusCode = 503; response.end('{"error":"synthetic outage"}'); return; }
      const invalid = persistent ? !repair : calls === (firstId === 'long-192' ? 2 : 1);
      if (invalid) rejected++; else accepted++;
      audit.push({ source: firstId, call: calls, status: 200, outcome: invalid ? 'incomplete' : 'valid' });
      const end = invalid ? { fragmentIndex: fragments.length - 1, scalarOffset: 1 } : { fragmentIndex: fragments.length, scalarOffset: 0 };
      const content = JSON.stringify({ parts: [{ kind: 'Problem', start: { fragmentIndex: 0, scalarOffset: 0 }, end, continuePrevious: source.previous !== null, summary: 'Synthetic recovery goal', tags: ['synthetic'] }] });
      response.end(JSON.stringify({ choices: [{ finish_reason: 'stop', message: { content } }] }));
    } catch (error) { fixtureFailure = error; response.statusCode = 500; response.end('{"error":"invalid controlled request"}'); }
  });
  let child: ChildProcess | undefined, rpc: Rpc | undefined, databaseStarted = false, successful = false;
  const log = createWriteStream(join(directory, 'native.log'), { mode: 0o600 });
  t.after(async () => {
    try { if (rpc !== undefined) await rpc.close(); if (child !== undefined) await stop(child); }
    finally {
      model.closeAllConnections(); await new Promise<void>(done => model.close(() => done())); log.end();
      if (databaseStarted) run(join(pg, 'pg_ctl'), ['-D', db, '-m', 'immediate', '-w', 'stop'], undefined);
      for (const hold of heldPorts.values()) await closed(hold);
      if (successful) await rm(directory, { recursive: true, force: true }); else console.error(`Synthetic native acceptance artifacts retained: ${directory}`);
    }
  });
  await new Promise<void>(done => model.listen(0, '127.0.0.1', done));
  const address = model.address(); assert.ok(address !== null && typeof address !== 'string');
  await writeFile(join(directory, 'db-password'), fixtureDatabasePassword, { mode: 0o600 });
  run(join(pg, 'initdb'), ['-D', db, '-A', 'scram-sha-256', '--pwfile', join(directory, 'db-password'), '-U', 'chronicle_test', '--no-locale', '--encoding=UTF8'], undefined);
  run(join(pg, 'pg_ctl'), ['-D', db, '-l', join(directory, 'postgres.log'), '-o', `-h 127.0.0.1 -p ${dbPort} -k ${directory}`, '-w', 'start'], undefined); databaseStarted = true;
  run(join(pg, 'createdb'), ['-h', '127.0.0.1', '-p', String(dbPort), '-U', 'chronicle_test', 'chronicle_test'], undefined);
  const sql = (query: string): string => run(join(pg, 'psql'), ['-X', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', String(dbPort), '-U', 'chronicle_test', '-d', 'chronicle_test', '-At', '-c', query], undefined).trim();
  const password = randomBytes(32).toString('base64url'); const token = randomBytes(32).toString('base64url');
  const hash = run(command[0], [...command.slice(1), 'password-hash'], password + '\n').trim(); assert.match(hash, /^pbkdf2-sha256\$/);
  for (const [name, value] of [['password', hash], ['db-password', fixtureDatabasePassword], ['model-key', ''], ['token', token]]) await writeFile(join(directory, name), value, { mode: 0o600 });
  const endpoint = { model: 'controlled-native-fixture', revision: 'v1', credentialFile: join(directory, 'model-key'), timeoutSeconds: 900, maxResponseBytes: 1_048_576 };
  const config = {
    listenHost: '127.0.0.1', listenPort: Number(new URL(base).port), allowedOrigin: base, secureCookies: false, allowInsecureHttp: false,
    jdbcUrl: `jdbc:postgresql://127.0.0.1:${dbPort}/chronicle_test`, databaseUser: 'chronicle_test', databasePasswordFile: join(directory, 'db-password'),
    databaseLimits: { maxConnections: 8, maxQueued: 32, queueTimeoutMs: 5000, connectTimeoutMs: 5000, statementTimeoutMs: 30000, lockTimeoutMs: 35000, idleTransactionTimeoutMs: 60000, socketTimeoutMs: 35000 },
    users: [{ id: 'owner', login: 'owner', passwordHashFile: join(directory, 'password'), enabled: true }],
    staticTokens: [{ id: randomUUID(), userId: 'owner', name: 'synthetic-ingest', scopes: ['Ingest'], tokenFile: join(directory, 'token') }],
    maxBodyBytes: 8_388_608, maxFiles: 4, maxFileBytes: 4_194_304, maxMessages: 1000, sessionTtlSeconds: 3600,
    annotation: { ...endpoint, endpoint: `http://127.0.0.1:${address.port}/chat/completions`, requestPolicy: { identity: 'glm-max-reasoning:responseTokens65536', responseTokens: 65536, body: { chat_template_kwargs: { reasoning_effort: 'max' } } } },
    embedding: { ...endpoint, endpoint: `http://127.0.0.1:${address.port}/embeddings`, dimensions: 3, queryPrefix: '', documentPrefix: '', sendDimensions: false },
    indexing: { annotationSessions: 1, embeddingRequests: 1, embeddingBatchSize: 16 },
  };
  const configFile = join(directory, 'config.json'); await writeFile(configFile, JSON.stringify(config), { mode: 0o600 });
  const start = async (): Promise<Rpc> => {
    child = spawn(command[0], [...command.slice(1), 'serve', configFile], { stdio: ['ignore', 'pipe', 'pipe'] });
    child.stdout!.pipe(log, { end: false }); child.stderr!.pipe(log, { end: false });
    let spawnFailure: Error | undefined; child.once('error', error => { spawnFailure = error; });
    await eventually(async () => {
      if (spawnFailure !== undefined) throw spawnFailure;
      assert.equal(child!.exitCode, null, `native exited during startup; see ${directory}/native.log`);
      try { return (await fetch(base + '/api/versions', { signal: AbortSignal.timeout(2_000) })).status; } catch { return 0; }
    }, status => status === 200);
    const login = await fetch(base + '/api/login', { method: 'POST', headers: { Origin: base, 'Content-Type': 'application/json' }, body: JSON.stringify(A.LoginRequest_JsonCodec.instance.encode(context, new A.LoginRequest('owner', password))), signal: AbortSignal.timeout(15_000) });
    assert.equal(login.status, 200); A.LoginResponse_JsonCodec.instance.decode(context, await login.json());
    const cookie = login.headers.get('set-cookie'); assert.ok(cookie !== null); return Rpc.connect(base, cookie.split(';')[0]);
  };
  const ingest = async (request: A.IngestRequest): Promise<A.IngestReceipt> => {
    const response = await fetch(base + '/api/ingest', { method: 'POST', headers: { Authorization: `Bearer ${token}`, Accept: UEBA_MEDIA_TYPE, 'Content-Type': UEBA_MEDIA_TYPE }, body: encodeUeba(A.IngestRequest.binCodec(), request), signal: AbortSignal.timeout(15_000) });
    assert.equal(response.status, 200);
    const receipt = await readReply(response, A.IngestReceipt.binCodec(), new Error('receipt too large'));
    assert.ok(receipt !== null); assert.equal(receipt.requestId, request.requestId); return receipt;
  };
  const job = async (id: string): Promise<A.JobInfo> => {
    if (fixtureFailure !== undefined) throw fixtureFailure;
    assert.ok(rpc !== undefined); const result = await rpc.call(new A.Operation_IngestStatus(0, 100)); assert.ok(result instanceof A.Result_Status);
    if (fixtureFailure !== undefined) throw fixtureFailure;
    const value = result.result.jobs.find(value => value.id === id); assert.ok(value !== undefined); return value;
  };
  const terminal = (id: string) => eventually(() => job(id), value => value.state === A.JobState.Complete || value.state === A.JobState.Failed);
  rpc = await start();
  const long = snapshot('long', 448);
  // The old request is a valid snapshot. Reject the representation before it creates a receipt or starts indexing.
  for (const [accept, status] of [['*/*', 406], [UEBA_MEDIA_TYPE, 415]] as const) {
    const refused = await fetch(base + '/api/ingest', { method: 'POST', headers: { Authorization: `Bearer ${token}`, Accept: accept, 'Content-Type': 'application/json' },
      body: JSON.stringify(A.IngestRequest.jsonCodec().encode(context, long)), signal: AbortSignal.timeout(15_000) });
    assert.equal(refused.status, status); assert.equal((await refused.arrayBuffer()).byteLength, 0);
    assert.equal(sql(`SELECT count(*) FROM ch_ingest_receipts WHERE request_id='${long.requestId}'`), '0');
  }
  const receipt = await ingest(long); const complete = await terminal(receipt.jobId);
  assert.equal(fixtureFailure, undefined, 'controlled model fixture must not fail its own assertions');
  assert.equal(complete.state, A.JobState.Complete, `seven-window source must complete, not exhaust five job claims (attempts=${complete.attempts}, completedWindows=${complete.completedWindows}, error=${complete.error}); controlled audit=${JSON.stringify(audit)}`);
  assert.equal(complete.attempts, 2); assert.equal(complete.completedWindows, 7); assert.equal(complete.totalWindows, 7);
  assert.equal([...annotations.values()].reduce((sum, count) => sum + count, 0), 15); assert.equal(rejected, 7); assert.equal(accepted, 7); assert.equal(outage, 1);
  assert.deepEqual([...annotations.entries()], Array.from({ length: 7 }, (_, window) => [`long-${window * 64}`, window === 3 ? 3 : 2]));
  assert.equal(embeddings.size, 448); for (const message of long.messages) assert.equal(embeddings.get(message.text), 1, 'accepted prefix source must be embedded exactly once');
  assert.equal(sql(`SELECT count(*) FROM ch_index_checkpoints WHERE job_id='${receipt.jobId}' AND stage='Annotation'`), '7');
  assert.equal(sql(`SELECT count(*)||'|'||count(*) FILTER (WHERE rejection_reason='annotation-partition-incomplete') FROM ch_annotation_attempts WHERE job_id='${receipt.jobId}'`), '15|7');
  const failedReceipt = await ingest(snapshot('persistent', 1)); const failed = await terminal(failedReceipt.jobId);
  assert.equal(failed.state, A.JobState.Failed); assert.equal(failed.error, 'annotation-attempts-exhausted'); assert.equal(failed.attempts, 1); assert.equal(persistentCalls, 5);
  const binding = sql(`SELECT run_id||'|'||annotation_retry_epoch FROM ch_jobs WHERE id='${failed.id}'`); const [runId, epoch] = binding.split('|');
  assert.match(runId, /^[0-9a-f-]{36}$/); assert.equal(epoch, '0');
  const historyQuery = `SELECT row_to_json(a)::text FROM ch_annotation_attempts a WHERE job_id='${failed.id}' AND retry_epoch=0 ORDER BY window_ordinal,attempt`;
  const history = sql(historyQuery); assert.equal(history.split('\n').length, 5);
  assert.equal(sql(`SELECT count(*) FROM ch_annotation_attempts WHERE job_id='${failed.id}' AND rejection_reason='annotation-partition-incomplete'`), '5');
  assert.equal(sql(`SELECT string_agg(attempt::text,',' ORDER BY attempt)||'|'||min(window_ordinal)||'|'||max(window_ordinal) FROM ch_annotation_attempts WHERE job_id='${failed.id}' AND retry_epoch=0`), '1,2,3,4,5|0|0');
  assert.ok(rpc !== undefined && child !== undefined); await rpc.close(); rpc = undefined; await stop(child); child = undefined;
  rpc = await start(); await pause(3_000);
  assert.equal((await job(failed.id)).state, A.JobState.Failed); assert.equal(persistentCalls, 5, 'restart must not reset a terminal annotation budget');
  assert.equal(sql(`SELECT run_id||'|'||annotation_retry_epoch FROM ch_jobs WHERE id='${failed.id}'`), binding);
  repair = true; assert.ok(rpc !== undefined); assert.ok(await rpc.call(new A.Operation_RetryJob(failed.id)) instanceof A.Result_Mutation);
  const repaired = await terminal(failed.id); assert.equal(repaired.state, A.JobState.Complete); assert.equal(persistentCalls, 6);
  assert.equal(sql(`SELECT run_id||'|'||annotation_retry_epoch FROM ch_jobs WHERE id='${failed.id}'`), `${runId}|1`);
  assert.equal(sql(historyQuery), history);
  assert.equal(sql(`SELECT retry_epoch||'|'||count(*) FROM ch_annotation_attempts WHERE job_id='${failed.id}' GROUP BY retry_epoch ORDER BY retry_epoch`), '0|5\n1|1');
  assert.equal(sql(`SELECT count(DISTINCT run_id) FROM ch_annotation_attempts WHERE job_id='${failed.id}'`), '1');
  assert.equal(sql(`SELECT count(*) FROM ch_annotation_attempts WHERE job_id='${failed.id}' AND retry_epoch=1 AND rejection_reason IS NULL`), '1');
  assert.equal(embeddings.get('persistent-0 synthetic source 😀'), 1); assert.equal(embeddings.size, 449);
  for (const count of embeddings.values()) assert.equal(count, 1);
  assert.equal([...annotations.values()].reduce((sum, count) => sum + count, 0), 21);
  assert.equal(rejected, 12); assert.equal(accepted, 8); assert.equal(outage, 1); assert.equal(fixtureFailure, undefined); successful = true;
});
