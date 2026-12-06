// Records what the real Haystack server of this repository answers to the calls of recall's adapter, on records
// written here. Run through tests/real/record.sh.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { join, resolve } from 'node:path';
import { HAYSTACK } from '../../src/haystack.ts';
import { HAYSTACK_CASES, verifyHaystack } from '../remote-cases.mjs';
import { finish, freePort, newToken, ownedDatabase, piSession, recordCases, scratch, serverExecutable, startServer, until, writeFixture, writePrivate } from './support.mjs';

const EXAMPLE_CONFIG = resolve(import.meta.dirname, '../../../../../../haystack/docs/scala-config.example.json');
const VERSION = '1.0.0';

/** A request id as the server wants one: a UUID of version 7. */
function requestId() {
  const bytes = randomBytes(16);
  let stamp = BigInt(Date.now());
  for (let index = 5; index >= 0; index--) { bytes[index] = Number(stamp & 255n); stamp >>= 8n; }
  bytes[6] = (bytes[6] & 15) | 112; bytes[8] = (bytes[8] & 63) | 128;
  const hex = bytes.toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** The records of the fixture: two projects, so that the project filter has something to leave out. */
const RECORDS = [
  ['recall-fixture:decision-kestrel-gateway', { title: 'Kestrel gateway restarts are done one node at a time', description: 'Decided after the rollout of build 1003: a kestrel gateway is restarted node by node, never the whole pool.', type: 'decision', tags: ['kestrel', 'gateway'] }],
  ['recall-fixture:pitfall-kestrel-queue', { title: 'The kestrel queue is not drained by a restart', description: 'A restart of the gateway leaves pending jobs in the queue; they are picked up again by the next worker.', type: 'pitfall', tags: ['kestrel'] }],
  ['recall-fixture:fact-harbour-ledger', { title: 'The harbour ledger is rebuilt nightly', description: 'The ledger of the harbour office is rebuilt every night from the manifests of the day.', type: 'fact', tags: ['harbour'] }],
  ['other-project:decision-kestrel-colours', { title: 'Kestrel dashboards use the gateway palette', description: 'Another project that also speaks of a kestrel gateway.', type: 'decision', tags: ['kestrel'] }],
];
const document = fields => JSON.stringify({ title: 't', description: 'd', fields: {}, type: 'fact', status: 'actual', importance: 'low', 'human-attention': 'cleared', links: [], tags: [], ...fields });

/** An embedding service of two dimensions: one for texts about the kestrel gateway or a restart, one for the rest. */
async function embeddingStub() {
  const server = createServer(async (request, response) => {
    const body = [];
    for await (const chunk of request) body.push(chunk);
    const { input } = JSON.parse(Buffer.concat(body).toString());
    const data = input.map((text, index) => ({ index, embedding: /kestrel|gateway|restart|reboot/i.test(text) ? [1, 0] : [0, 1] }));
    response.setHeader('Content-Type', 'application/json');
    response.end(JSON.stringify({ data }));
  });
  await new Promise(done => server.listen(0, '127.0.0.1', done));
  return server;
}

try {
  const directory = scratch('haystack');
  const database = ownedDatabase('haystack');
  const port = await freePort(), base = `http://127.0.0.1:${port}`;
  const { token, sha256 } = newToken();
  const embedding = await embeddingStub();
  const config = JSON.parse(readFileSync(EXAMPLE_CONFIG, 'utf8'));
  Object.assign(config, { listenPort: port, webRoot: null, authReloadMs: 100, database });
  Object.assign(config.auth, { cookieSecure: false, allowedHosts: ['127.0.0.1', 'localhost'], allowedOrigins: [base],
    users: [{ id: 'recorder', type: 'agent', displayName: 'Recorder', enabled: true, tokens: [{ id: 'default', hashFile: writePrivate(join(directory, 'recorder.sha'), `${sha256}\n`) }] }] });
  Object.assign(config.retrieval, { embedding: { operationUrl: `http://127.0.0.1:${embedding.address().port}/embeddings`, model: 'controlled-fixture', revision: 'immutable-fixture-v1',
    dimensions: 2, sendDimensions: true, documentPrefix: 'DOC:', queryPrefix: 'QUERY:', normalization: 'cosine', credentialFile: writePrivate(join(directory, 'model-key'), ''),
    deadlineMs: 5000, maxResponseBytes: 65536, maxBatch: 4, maxInputBytes: 8192, maxRequestBytes: 65536 } });
  writeFileSync(join(directory, 'config.json'), JSON.stringify(config));
  const executable = serverExecutable('haystack');
  await startServer('the Haystack server', executable, ['serve', join(directory, 'config.json')], /^haystack: ready$/m);

  const headers = { 'Content-Type': 'application/json', 'X-Haystack-Version': VERSION, Authorization: `Bearer ${token}` };
  for (const [key, fields] of RECORDS) {
    const response = await fetch(`${base}/api/v1/put`, { method: 'POST', headers, body: JSON.stringify({ key, document: { json: document(fields) }, expectedRevision: 0, requestId: requestId() }) });
    assert.equal(response.status, 200, `put ${key}: ${await response.text()}`);
  }

  const session = await piSession({ prepare: agentDir => {
    writePrivate(join(agentDir, 'mcp.json'), JSON.stringify({ mcpServers: { haystack: { url: `${base}/mcp`, headers: { Authorization: `Bearer ${token}` }, exposure: 'deferred' } } }));
  } });
  // The records are embedded in the background: a ranking is whole once nothing is pending.
  const probe = HAYSTACK.plan(HAYSTACK_CASES.find(each => each.name === 'hybrid, the project').query).call;
  await until('every record is embedded', async () => (await session.call(probe.tool, probe.args)).structured?.structuredContent?.pending === '0' ? true : null);

  const cases = await recordCases(HAYSTACK, HAYSTACK_CASES, session);
  verifyHaystack(cases);
  writeFixture('haystack', executable, cases);
  console.log(await session.recall({ query: 'kestrel gateway restart', sources: ['haystack'], limit: 2 }));
  assert.deepEqual(session.errors, []);
} finally {
  await finish();
}
