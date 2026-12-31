// Records what the real Chronicle server of this repository answers to the calls of recall's adapter, on sessions
// uploaded here and indexed by the server with a stand-in for its two models. Run through tests/real/record.sh.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { join, resolve } from 'node:path';
import { CHRONICLE } from '../../src/chronicle.ts';
import { codec, mediaType } from '../../../../../../scripts/ueba_fixture.mjs';
import { mcpTool } from '../../src/mcp.ts';
import { CHRONICLE_CASES, FIXTURE_PROJECT, verifyChronicle } from '../remote-cases.mjs';
import { finish, freePort, newToken, ownedDatabase, piSession, recordCases, scratch, serverExecutable, startServer, until, writeFixture, writePrivate } from './support.mjs';

const EXAMPLE_CONFIG = resolve(import.meta.dirname, '../../../../../../chronicle/config.example.json');
const DIMENSIONS = 3;

/**
 * The sessions of the fixture: four of the project of the session that asks and two of other projects. Two start
 * within a millisecond of the beginning of 1 December, one before it and one after, at fractions that only a
 * comparison to the microsecond tells apart. The words kestrel and gateway stand side by side in four of them (one
 * with the word harbour) and apart in one. The last has one message of 6,000 bytes, more than a read's anchor holds.
 */
const SESSIONS = [
  { name: 'gateway-drain', title: 'Gateway pool drain', project: FIXTURE_PROJECT.directory, startedAt: '2026-11-30T23:59:59.999500Z', messages: [
    ['user', 'Drain the pool before midnight.'],
    ['assistant', 'The gateway of the kestrel pool was drained.'],
  ] },
  { name: 'kestrel-audit', title: 'Kestrel gateway audit', project: FIXTURE_PROJECT.directory, startedAt: '2026-12-01T00:00:00.000100Z', messages: [
    ['user', 'Audit the configuration.'],
    ['assistant', 'The kestrel gateway audit found nothing to change.'],
  ] },
  { name: 'kestrel-rollout', title: 'Kestrel gateway rollout', project: FIXTURE_PROJECT.directory, startedAt: '2026-11-20T10:00:00.000Z', messages: [
    ['user', 'Roll out build 1003 to the kestrel gateway.'],
    ['assistant', 'The kestrel gateway was restarted node by node; the queue kept its pending jobs.'],
  ] },
  { name: 'harbour-ledger', title: 'Harbour ledger rebuild', project: FIXTURE_PROJECT.directory, startedAt: '2026-12-02T09:00:00.000Z', messages: [
    ['user', 'Rebuild the harbour ledger from the manifests of the day.'],
    ['assistant', 'The harbour ledger rebuild waits for the kestrel gateway restart to end.'],
  ] },
  { name: 'kestrel-palette', title: 'Kestrel dashboards', project: '/fixture/worktrees/other-project', startedAt: '2026-11-25T12:00:00.000Z', messages: [
    ['user', 'Choose colours for the dashboards.'],
    ['assistant', 'The dashboards use the palette of the kestrel gateway.'],
  ] },
  { name: 'zephyrine-manifest', title: 'Zephyrine manifest', project: '/fixture/worktrees/long-project', startedAt: '2026-11-10T08:00:00.000Z', messages: [
    ['user', 'Zephyrine manifest. '.repeat(300)],
  ] },
];

/** The upload of one session, as a collector sends it. */
function ingestRequest({ name, title, project, startedAt, messages }) {
  const sent = messages.map(([role, text], index) => ({ id: `${name}-${index}`, parentId: index === 0 ? null : `${name}-${index - 1}`, role, text, timestamp: startedAt, recordIndex: index }));
  const content = `${sent.map(message => JSON.stringify({ id: message.id, role: message.role, text: message.text })).join('\n')}\n`;
  const digest = createHash('sha256').update(content).digest('hex');
  return { requestId: randomUUID(), source: { collectorNamespace: 'recall-fixture', discoveryRootId: 'recall-fixture-root', format: 'Pi', producerSessionId: name, subagentId: null },
    expectedRevision: 0, digest, completion: 'Closed', redacted: true,
    metadata: { title, project, workdir: project, gitRemote: null, gitBranch: null, gitCommit: null, producer: 'Pi', model: 'fixture-model', startedAt, endedAt: null, tags: [] },
    messages: sent, files: [{ path: 'session.jsonl', sha256: digest, content }] };
}

/**
 * A stand-in for the server's two models, as its own suites use one: the annotator makes one passage of each window
 * it is shown, and the embedder puts texts about the kestrel gateway one way and the rest another.
 */
async function modelStub() {
  const server = createServer(async (request, response) => {
    const body = [];
    for await (const chunk of request) body.push(chunk);
    const payload = JSON.parse(Buffer.concat(body).toString());
    response.setHeader('Content-Type', 'application/json');
    if (request.url === '/v1/embeddings') {
      response.end(JSON.stringify({ data: payload.input.map((text, index) => ({ index, embedding: /kestrel|gateway/i.test(text) ? [1, 0.125, 0] : [0.125, 1, 0.25] })) }));
      return;
    }
    assert.equal(request.url, '/v1/chat/completions');
    const source = JSON.parse(payload.messages[1].content);
    const content = JSON.stringify({ parts: [{ kind: 'Problem', start: { fragmentIndex: 0, scalarOffset: 0 }, end: { fragmentIndex: source.fragments.length, scalarOffset: 0 },
      continuePrevious: source.previous !== null && source.previous !== undefined, summary: 'A passage of the recall fixture', tags: ['fixture'] }] });
    response.end(JSON.stringify({ choices: [{ finish_reason: 'stop', message: { role: 'assistant', content } }] }));
  });
  await new Promise(done => server.listen(0, '127.0.0.1', done));
  return server;
}

let models = null;
try {
  const directory = scratch('chronicle');
  const database = ownedDatabase('chronicle');
  const port = await freePort(), base = `http://127.0.0.1:${port}`;
  const { token } = newToken();
  models = await modelStub();
  const stub = `http://127.0.0.1:${models.address().port}/v1`;
  const executable = serverExecutable('chronicle');
  const credential = writePrivate(join(directory, 'model-key'), '');
  const config = JSON.parse(readFileSync(EXAMPLE_CONFIG, 'utf8'));
  delete config.accounts;
  Object.assign(config, { listenPort: port, allowedOrigin: base, secureCookies: false, allowInsecureHttp: false,
    jdbcUrl: database.jdbcUrl, databaseUser: database.user, databasePasswordFile: database.passwordFile, databaseLimits: database.limits,
    users: [{ id: 'recorder', login: 'recorder', enabled: true,
      passwordHashFile: writePrivate(join(directory, 'password-hash'), execFileSync(executable, ['password-hash'], { input: `${newToken().token}\n`, encoding: 'utf8', timeout: 60_000 })) }],
    staticTokens: [{ id: randomUUID(), userId: 'recorder', name: 'recall-fixture', scopes: ['Ingest', 'Read'], tokenFile: writePrivate(join(directory, 'token'), `${token}\n`) }] });
  Object.assign(config.annotation, { endpoint: `${stub}/chat/completions`, credentialFile: credential });
  Object.assign(config.embedding, { endpoint: `${stub}/embeddings`, credentialFile: credential, dimensions: DIMENSIONS });
  await startServer('the Chronicle server', executable, ['serve', writePrivate(join(directory, 'config.json'), JSON.stringify(config))], /./);
  await until('the Chronicle server answers', async () => {
    try { return (await fetch(`${base}/api/versions`, { headers: { Accept: mediaType } })).status === 200 ? true : null; } catch { return null; }
  });

  const ingest = await codec('chronicle', 'IngestRequest'), receipt = await codec('chronicle', 'IngestReceipt');
  for (const session of SESSIONS) {
    const request = ingestRequest(session);
    const response = await fetch(`${base}/api/ingest`, { method: 'POST', headers: { Accept: mediaType, 'Content-Type': mediaType, Authorization: `Bearer ${token}` }, body: ingest.encode(request) });
    assert.equal(response.status, 200, `ingest ${session.name}`);
    assert.equal(response.headers.get('Content-Type'), mediaType);
    assert.equal(receipt.decode(new Uint8Array(await response.arrayBuffer())).requestId, request.requestId);
  }

  const session = await piSession({ prepare: agentDir => {
    writePrivate(join(agentDir, 'mcp.json'), JSON.stringify({ mcpServers: { chronicle: { url: `${base}/mcp`, headers: { Authorization: `Bearer ${token}` }, exposure: 'deferred' } } }));
  } });
  // A session is searchable once its indexing job is complete.
  await until('every session is indexed', async () => {
    const status = await session.call(mcpTool('chronicle', 'ingest_status'), { offset: 0, limit: 20 });
    const jobs = JSON.parse(status.text).Status.result.jobs;
    assert.ok(jobs.every(job => job.state !== 'Failed'), status.text);
    return jobs.length === SESSIONS.length && jobs.every(job => job.state === 'Complete') ? true : null;
  });

  const cases = await recordCases(CHRONICLE, CHRONICLE_CASES, session);
  verifyChronicle(cases);
  writeFixture('chronicle', executable, cases, []);
  console.log(await session.recall({ query: 'kestrel gateway', sources: ['chronicle'], scope: 'all', limit: 2 }));
  assert.deepEqual(session.errors, []);
} finally {
  if (models !== null) { models.close(); models.closeAllConnections(); }
  await finish();
}
