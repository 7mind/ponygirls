// The three services of the fixture, for as long as the canary runs: Haystack, Chronicle and Manure, each the server
// of this repository on its own database of the disposable PostgreSQL cluster that `with-service-postgres` made for
// this process, filled with the content of content.mjs. Started through up.sh. What it shares with the recording
// scripts of the unit (nix/pkg/pi-extensions/ponygirls-recall/tests/real/) is imported from their support.mjs; what
// differs is here: three servers at once, the fixture's content, the embedding service that is given, and a life
// that ends when it is told to.
//
//   node services.mjs --project FIXTURE_PROJECT --control DIRECTORY --lifetime-seconds N
//
// The embedding service of a server is the one that the environment names (RC2_EMBEDDING_OPERATION_URL,
// RC2_EMBEDDING_MANIFEST_URL, RC2_EMBEDDING_KEY_FILE: the path is passed to the servers' configurations and the file
// is never opened here); without them each server gets the recording scripts' stub. Writes CONTROL/state.json (how a
// session reaches the servers: tokens of this run's own servers) once every item is indexed and embedded; stops the
// Haystack server alone when CONTROL/stop-haystack appears (then writes CONTROL/haystack-stopped), starts it again on
// its database when CONTROL/start-haystack appears (then writes CONTROL/haystack-started), and stops everything when
// CONTROL/stop appears or the lifetime ends.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { join, resolve } from 'node:path';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { codec, mediaType } from '../../../ueba_fixture.mjs';
import { ARTIFACTS, ARTIFACT_HOST, ARTIFACT_PAYLOAD, OTHER_ARTIFACTS, OTHER_HAYSTACK_PROJECT, OTHER_PROJECT_PATH, OTHER_RECORDS, OTHER_SESSIONS, RECORDS, SESSIONS } from './content.mjs';

const REAL = resolve(import.meta.dirname, '../../../../nix/pkg/pi-extensions/ponygirls-recall/tests/real');
const REPOSITORY = resolve(import.meta.dirname, '../../../..');
const { embeddingStub, finish, freePort, newToken, ownedDatabase, piSession, scratch, serverExecutable, startServer, until, writePrivate } = await import(join(REAL, 'support.mjs'));
const { mcpTool } = await import(join(REAL, '../../src/mcp.ts'));

const options = namedArguments(process.argv.slice(2), ['project', 'control', 'lifetime-seconds'], 'usage: node services.mjs --project FIXTURE_PROJECT --control DIRECTORY --lifetime-seconds N');
const PROJECT = options.project;
const PROJECT_NAME = PROJECT.split('/').at(-1);
const embeddingGiven = ['RC2_EMBEDDING_OPERATION_URL', 'RC2_EMBEDDING_MANIFEST_URL', 'RC2_EMBEDDING_KEY_FILE'].map((name) => process.env[name]);
const REAL_EMBEDDING = embeddingGiven.every((value) => value !== undefined && value !== '');
const [OPERATION_URL, MANIFEST_URL, KEY_FILE] = embeddingGiven;
const say = (text) => console.log(`${new Date().toISOString()} ${text}`);
/** The line Pi lists a deferred server by, as the deployed configuration gives it (nix/hm/<service>/listing.txt). */
const listing = (service) => readFileSync(join(REPOSITORY, 'nix', 'hm', service, 'listing.txt'), 'utf8').replace(/\n$/u, '');

/** A request id as Haystack wants one: a UUID of version 7 (as tests/real/haystack.mjs makes it). */
function requestId() {
  const bytes = randomBytes(16);
  let stamp = BigInt(Date.now());
  for (let index = 5; index >= 0; index--) { bytes[index] = Number(stamp & 255n); stamp >>= 8n; }
  bytes[6] = (bytes[6] & 15) | 112; bytes[8] = (bytes[8] & 63) | 128;
  const hex = bytes.toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** The upload of one session, as a collector sends it (as tests/real/chronicle.mjs makes it). */
function ingestRequest({ name, title, startedAt, messages }, project) {
  const sent = messages.map(([role, text], index) => ({ id: `${name}-${index}`, parentId: index === 0 ? null : `${name}-${index - 1}`, role, text, timestamp: startedAt, recordIndex: index }));
  const content = `${sent.map((message) => JSON.stringify({ id: message.id, role: message.role, text: message.text })).join('\n')}\n`;
  const digest = createHash('sha256').update(content).digest('hex');
  return { requestId: randomUUID(), source: { collectorNamespace: 'workstation', discoveryRootId: 'workstation-root', format: 'Pi', producerSessionId: name, subagentId: null },
    expectedRevision: 0, digest, completion: 'Closed', redacted: true,
    metadata: { title, project, workdir: project, gitRemote: null, gitBranch: null, gitCommit: null, producer: 'Pi', model: 'fixture-model', startedAt, endedAt: null, tags: [] },
    messages: sent, files: [{ path: 'session.jsonl', sha256: digest, content }] };
}

/**
 * A stand-in for Chronicle's annotating model, as its own suites use one: one passage of each window it is shown,
 * with a summary that says nothing. With `embeddings` it also answers the embedding operation with a vector that
 * carries no meaning (the harsher case: a search by meaning then ranks arbitrarily).
 */
async function modelStub(dimensions) {
  const server = createServer(async (request, response) => {
    const body = [];
    for await (const chunk of request) body.push(chunk);
    const payload = JSON.parse(Buffer.concat(body).toString());
    response.setHeader('Content-Type', 'application/json');
    if (request.url === '/v1/embeddings') { response.end(JSON.stringify({ data: payload.input.map((text, index) => ({ index, embedding: stubVector(text, dimensions) })) })); return; }
    assert.equal(request.url, '/v1/chat/completions');
    const source = JSON.parse(payload.messages[1].content);
    const content = JSON.stringify({ parts: [{ kind: 'Problem', start: { fragmentIndex: 0, scalarOffset: 0 }, end: { fragmentIndex: source.fragments.length, scalarOffset: 0 },
      continuePrevious: source.previous !== null && source.previous !== undefined, summary: 'A part of a session', tags: [] }] });
    response.end(JSON.stringify({ choices: [{ finish_reason: 'stop', message: { role: 'assistant', content } }] }));
  });
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  return server;
}
/** A vector made of a text's digest: equal texts lie together and nothing else does. */
function stubVector(text, dimensions) {
  const digest = createHash('sha256').update(text).digest();
  return Array.from({ length: dimensions }, (_unused, index) => digest[index % digest.length] / 255 - 0.5);
}

/**
 * Starts the Haystack server on its configuration and waits until it is ready. It is started here and not through the
 * shared helper: this server alone is stopped while the others go on, and started again on the same database.
 */
async function startHaystack(configFile) {
  let output = '';
  const child = spawn(serverExecutable('haystack'), ['serve', configFile], { stdio: ['ignore', 'pipe', 'pipe'] });
  child.exited = null;
  child.on('exit', (code, signal) => { child.exited = { code, signal }; });
  for (const stream of [child.stdout, child.stderr]) stream.on('data', (chunk) => { output = `${output}${chunk}`.slice(-8000); });
  haystackChild = child;
  try {
    await until('the Haystack server is ready', () => { assert.equal(child.exited, null, 'the Haystack server ended before it was ready'); return /^haystack: ready$/m.test(output) ? true : null; });
  } catch (error) { throw new Error(`${error.message}\n${output.slice(-3000)}`); }
}

let models = null;
let haystackChild = null;
try {
  const directory = scratch('services');
  mkdirSync(options.control, { recursive: true, mode: 0o700 });
  const emptyKey = writePrivate(join(directory, 'model-key'), '');

  // 1. Haystack.
  const haystackPort = await freePort();
  const haystackBase = `http://127.0.0.1:${haystackPort}`;
  const haystackToken = newToken();
  {
    const config = JSON.parse(readFileSync(join(REPOSITORY, 'haystack/docs/scala-config.example.json'), 'utf8'));
    Object.assign(config, { listenPort: haystackPort, webRoot: null, authReloadMs: 100, database: ownedDatabase('haystack') });
    Object.assign(config.auth, { cookieSecure: false, allowedHosts: ['127.0.0.1', 'localhost'], allowedOrigins: [haystackBase],
      users: [{ id: 'agent', type: 'agent', displayName: 'Agent', enabled: true, tokens: [{ id: 'default', hashFile: writePrivate(join(directory, 'haystack.sha'), `${haystackToken.sha256}\n`) }] }] });
    const transport = { deadlineMs: 15000, maxResponseBytes: 4194304, maxBatch: 4, maxInputBytes: 16384, maxRequestBytes: 262144 };
    const embedding = REAL_EMBEDDING ? { operationUrl: OPERATION_URL, manifestUrl: MANIFEST_URL, credentialFile: KEY_FILE, ...transport }
      : { operationUrl: await embeddingStub('/embeddings', (text) => stubVector(text, 8)), model: 'stub', revision: 'stub-v1', dimensions: 8, sendDimensions: true, documentPrefix: 'DOC:', queryPrefix: 'QUERY:', normalization: 'cosine', credentialFile: emptyKey, ...transport };
    Object.assign(config.retrieval, { maxChunkBytes: 4096, embedding });
    writeFileSync(join(directory, 'haystack.json'), JSON.stringify(config), { mode: 0o600 });
    await startHaystack(join(directory, 'haystack.json'));
    const headers = { Accept: mediaType, 'Content-Type': mediaType, 'X-Haystack-Version': '1.0.0', Authorization: `Bearer ${haystackToken.token}` };
    const request = await codec('haystack', 'PutRequest'), reply = await codec('haystack', 'PutResult');
    const put = async (project, { name, type, title, description, tags }) => {
      const document = JSON.stringify({ title, description, fields: {}, type, status: 'actual', importance: 'low', 'human-attention': 'cleared', links: [], tags });
      const key = `${project}:${name}`;
      const response = await fetch(`${haystackBase}/api/v1/put`, { method: 'POST', headers, body: request.encode({ key, document: { json: document }, expectedRevision: 0, requestId: requestId() }) });
      assert.equal(response.status, 200, `put ${name}`);
      assert.equal(response.headers.get('Content-Type'), mediaType);
      assert.equal(reply.decode(new Uint8Array(await response.arrayBuffer())).key, key);
    };
    for (const item of RECORDS) await put(PROJECT_NAME, item);
    for (const item of OTHER_RECORDS) await put(OTHER_HAYSTACK_PROJECT, item);
    say(`haystack: ${RECORDS.length + OTHER_RECORDS.length} records put; embedding ${REAL_EMBEDDING ? 'the given service' : 'stub'}`);
  }

  // 2. Chronicle.
  const chroniclePort = await freePort();
  const chronicleBase = `http://127.0.0.1:${chroniclePort}`;
  const chronicleToken = newToken();
  {
    const STUB_DIMENSIONS = 8;
    models = await modelStub(STUB_DIMENSIONS);
    const stub = `http://127.0.0.1:${models.address().port}/v1`;
    const executable = serverExecutable('chronicle');
    const config = JSON.parse(readFileSync(join(REPOSITORY, 'chronicle/config.example.json'), 'utf8'));
    delete config.accounts;
    const database = ownedDatabase('chronicle');
    Object.assign(config, { listenPort: chroniclePort, allowedOrigin: chronicleBase, secureCookies: false, allowInsecureHttp: false,
      jdbcUrl: database.jdbcUrl, databaseUser: database.user, databasePasswordFile: database.passwordFile, databaseLimits: database.limits,
      users: [{ id: 'agent', login: 'agent', enabled: true,
        passwordHashFile: writePrivate(join(directory, 'chronicle-password-hash'), execFileSync(executable, ['password-hash'], { input: `${newToken().token}\n`, encoding: 'utf8', timeout: 60_000 })) }],
      staticTokens: [{ id: randomUUID(), userId: 'agent', name: 'agent', scopes: ['Ingest', 'Read'], tokenFile: writePrivate(join(directory, 'chronicle-token'), `${chronicleToken.token}\n`) }] });
    Object.assign(config.annotation, { endpoint: `${stub}/chat/completions`, credentialFile: emptyKey });
    config.embedding = REAL_EMBEDDING ? { endpoint: OPERATION_URL, manifestUrl: MANIFEST_URL, credentialFile: KEY_FILE, timeoutSeconds: 60, maxResponseBytes: 4194304 }
      : { ...config.embedding, endpoint: `${stub}/embeddings`, credentialFile: emptyKey, dimensions: STUB_DIMENSIONS };
    await startServer('the Chronicle server', executable, ['serve', writePrivate(join(directory, 'chronicle.json'), JSON.stringify(config))], /./);
    await until('the Chronicle server answers', async () => { try { return (await fetch(`${chronicleBase}/api/versions`, { headers: { Accept: mediaType } })).status === 200 ? true : null; } catch { return null; } });
    const request = await codec('chronicle', 'IngestRequest'), receipt = await codec('chronicle', 'IngestReceipt');
    const ingest = async (item, project) => {
      const value = ingestRequest(item, project);
      const response = await fetch(`${chronicleBase}/api/ingest`, { method: 'POST', headers: { Accept: mediaType, 'Content-Type': mediaType, Authorization: `Bearer ${chronicleToken.token}` }, body: request.encode(value) });
      assert.equal(response.status, 200, `ingest ${item.name}`);
      assert.equal(response.headers.get('Content-Type'), mediaType);
      assert.equal(receipt.decode(new Uint8Array(await response.arrayBuffer())).requestId, value.requestId);
    };
    for (const item of SESSIONS) await ingest(item, PROJECT);
    for (const item of OTHER_SESSIONS) await ingest(item, OTHER_PROJECT_PATH);
    say(`chronicle: ${SESSIONS.length + OTHER_SESSIONS.length} sessions uploaded; embedding ${REAL_EMBEDDING ? 'the given service' : 'stub'}; the annotating model is a stub`);
  }

  // 3. Manure.
  const clients = process.env.RECALL_REAL_MANURE_CLIENTS;
  assert.ok(clients !== undefined && clients !== '', 'run through up.sh, which builds the Manure clients');
  const manureToken = newToken();
  let manureConnection;
  {
    mkdirSync(join(directory, 'manure-data'), { mode: 0o700 });
    const transport = { deadlineMs: 30000, maxResponseBytes: 4194304, maxBatch: 8, maxInputBytes: 262144, maxRequestBytes: 4194304, maxConcurrent: 2, maxQueued: 4, batchSize: 1, leaseSeconds: 3, pollIntervalMs: 500 };
    const embedding = REAL_EMBEDDING ? { operationUrl: OPERATION_URL, manifestUrl: MANIFEST_URL, credentialFile: KEY_FILE, ...transport }
      : { operationUrl: await embeddingStub('/v1/embeddings', (text) => stubVector(text, 8)), model: 'stub', revision: 'stub-v1', dimensions: 8, sendDimensions: true, documentPrefix: 'doc: ', queryPrefix: 'query: ', normalization: 'cosine', credentialFile: emptyKey, ...transport };
    const config = {
      data_dir: join(directory, 'manure-data'), api_origin: 'http://127.0.0.1:0', listen_address: '127.0.0.1', port: 0, content_mode: 'path', content_suffix: '', loopback_dev: true,
      chunk_bytes: 262144, sweep_interval_s: 3600, rate_limit_per_min: 100000, dashboard_dir: null, unlock_shell_dir: null, viewer_dir: null, native_mode: 'linked', posix_library: null,
      database: ownedDatabase('manure'), embedding,
      users: [{ id: 'agent', type: 'agent', tokens: [{ id: 'primary', hashFile: writePrivate(join(directory, 'manure.digest'), `${manureToken.sha256}\n`) }] }],
    };
    const server = await startServer('the Manure server', serverExecutable('manure'), ['serve', writePrivate(join(directory, 'manure.json'), JSON.stringify(config))], /^MANURE_READY .+$/m);
    const { apiOrigin } = JSON.parse(/^MANURE_READY (.+)$/m.exec(server.output())[1]);
    manureConnection = { MANURE_URL: apiOrigin, MANURE_TOKEN: manureToken.token, MANURE_CACHE_DIR: join(directory, 'manure-cache'), MANURE_ALLOW_INSECURE_HTTP: '1' };
    const upload = ({ name, tags }, project, index) => {
      const file = join(directory, `artifact-${index}.txt`);
      writeFileSync(file, ARTIFACT_PAYLOAD);
      execFileSync(join(clients, 'bin', 'manure'), ['upload', file, '--access', 'internal', '--name', name, ...tags.flatMap((tag) => ['--tag', tag]), '--hostname', ARTIFACT_HOST, '--project-path', project, '--json'],
        { env: { ...process.env, ...manureConnection }, stdio: ['ignore', 'ignore', 'inherit'], timeout: 60_000 });
    };
    ARTIFACTS.forEach((item, index) => upload(item, PROJECT, index));
    OTHER_ARTIFACTS.forEach((item, index) => upload(item, OTHER_PROJECT_PATH, ARTIFACTS.length + index));
    say(`manure: ${ARTIFACTS.length + OTHER_ARTIFACTS.length} artifacts uploaded; embedding ${REAL_EMBEDDING ? 'the given service' : 'stub'}`);
  }

  // How a session reaches the three, with the exposure of the deployed configuration (nix/hm/pi.nix, haystack.nix,
  // chronicle.nix, manure.nix): every server deferred behind tool_search and listed by its line; of Haystack the
  // three reading tools declared directly.
  const mcp = { mcpServers: {
    haystack: { type: 'http', url: `${haystackBase}/mcp`, headers: { Authorization: `Bearer ${haystackToken.token}` }, description: listing('haystack'), toolExposure: { get: 'direct', search: 'direct', retrieve: 'direct' }, exposure: 'deferred' },
    chronicle: { type: 'http', url: `${chronicleBase}/mcp`, headers: { Authorization: `Bearer ${chronicleToken.token}` }, description: listing('chronicle'), exposure: 'deferred' },
    manure: { type: 'stdio', command: join(clients, 'bin', 'manure-mcp'), env: manureConnection, description: listing('manure'), exposure: 'deferred' },
  } };

  // Everything is searchable once Haystack and Manure have embedded every item and Chronicle has indexed every session.
  const session = await piSession({ prepare: (agentDir) => { writePrivate(join(agentDir, 'mcp.json'), JSON.stringify(mcp)); } });
  await until('every Haystack record is embedded', async () => (await session.call(mcpTool('haystack', 'retrieve'), { query: 'export', mode: 'hybrid', limit: 1 })).structured?.structuredContent?.pending === '0' ? true : null);
  say('haystack: nothing pending');
  await until('every Chronicle session is indexed', async () => {
    const status = await session.call(mcpTool('chronicle', 'ingest_status'), { offset: 0, limit: 50 });
    const jobs = JSON.parse(status.text).Status.result.jobs;
    assert.ok(jobs.every((job) => job.state !== 'Failed'), status.text.slice(0, 2000));
    return jobs.length === SESSIONS.length + OTHER_SESSIONS.length && jobs.every((job) => job.state === 'Complete') ? true : null;
  });
  say('chronicle: every job complete');
  await until('every Manure artifact is embedded', async () => {
    const page = (await session.call(mcpTool('manure', 'search'), { query: 'mode:hybrid text:"report"', limit: 50 })).structured?.structuredContent;
    return page?.pending_note === null && page.hits.length === ARTIFACTS.length + OTHER_ARTIFACTS.length ? true : null;
  });
  say('manure: nothing pending');
  // What recall answers here, with the three remote sources alone (this session has no journal and no archive): for the log.
  for (const query of ['nightly export of Haystack file', 'compression level backups Chronicle', 'badge colour exhausted quota']) {
    say(`recall ${JSON.stringify(query)} from ${session.cwd}, scope all:\n${await session.recall({ query, scope: 'all', limit: 3 })}`);
  }
  say(`tools of the session: ${session.session.getAllTools().map((tool) => tool.name).sort().join(', ')}`);

  writePrivate(join(options.control, 'state.json'), JSON.stringify({ project: PROJECT, embedding: REAL_EMBEDDING ? 'given' : 'stub', mcp, counts: { records: RECORDS.length + OTHER_RECORDS.length, sessions: SESSIONS.length + OTHER_SESSIONS.length, artifacts: ARTIFACTS.length + OTHER_ARTIFACTS.length } }));
  say('ready: state.json written');

  const end = Date.now() + Number(options['lifetime-seconds']) * 1000;
  while (Date.now() < end && !existsSync(join(options.control, 'stop'))) {
    if (existsSync(join(options.control, 'stop-haystack')) && haystackChild.exited === null) {
      haystackChild.kill('SIGTERM');
      await until('the Haystack server ends', () => haystackChild.exited);
      rmSync(join(options.control, 'haystack-started'), { force: true });
      writeFileSync(join(options.control, 'haystack-stopped'), `${new Date().toISOString()}\n`);
      say('haystack: stopped on request');
    }
    if (existsSync(join(options.control, 'start-haystack')) && haystackChild.exited !== null) {
      for (const name of ['stop-haystack', 'haystack-stopped', 'start-haystack']) rmSync(join(options.control, name), { force: true });
      for (const name of readdirSync(options.control)) if (name.startsWith('ready-')) rmSync(join(options.control, name), { force: true });
      await startHaystack(join(directory, 'haystack.json'));
      writeFileSync(join(options.control, 'haystack-started'), `${new Date().toISOString()}\n`);
      say('haystack: started again on request');
    }
    await new Promise((done) => setTimeout(done, 300));
  }
  say('stopping');
} finally {
  if (haystackChild !== null && haystackChild.exited === null) { haystackChild.kill('SIGTERM'); await until('the Haystack server ends', () => haystackChild.exited).catch(() => haystackChild.kill('SIGKILL')); }
  if (models !== null) { models.close(); models.closeAllConnections(); }
  await finish();
}
process.exit(0);
