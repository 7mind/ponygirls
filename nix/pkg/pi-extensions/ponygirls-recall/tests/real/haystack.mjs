// Records what the real Haystack server of this repository answers to the calls of recall's adapter, on records
// written here. Run through tests/real/record.sh.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { HAYSTACK } from '../../src/haystack.ts';
import { codec, mediaType } from '../../../../../../scripts/ueba_fixture.mjs';
import { HAYSTACK_CASES, verifyHaystack } from '../remote-cases.mjs';
import { embeddingStub, finish, freePort, newToken, ownedDatabase, piSession, recordCases, scratch, serverExecutable, startServer, until, writeFixture, writePrivate } from './support.mjs';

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

/**
 * The records of the fixture: two projects, so that the project filter has something to leave out. The words kestrel
 * and gateway stand side by side in three descriptions (one of them with the word queue) and apart in one.
 */
const RECORDS = [
  ['recall-fixture:decision-kestrel-gateway', { title: 'Restarts are done one node at a time', description: 'Decided after the rollout of build 1003: a kestrel gateway is restarted node by node, never the whole pool.', type: 'decision', tags: ['restart'] }],
  ['recall-fixture:pitfall-kestrel-queue', { title: 'A restart does not drain the queue', description: 'A kestrel gateway restart leaves pending jobs in the queue; the next worker picks them up.', type: 'pitfall', tags: ['restart'] }],
  ['recall-fixture:fact-gateway-pool', { title: 'The pool has one way in', description: 'The gateway in front of the kestrel pool is the only way in.', type: 'fact', tags: ['pool'] }],
  ['recall-fixture:fact-harbour-ledger', { title: 'The harbour ledger is rebuilt nightly', description: 'The ledger of the harbour office is rebuilt every night from the manifests of the day.', type: 'fact', tags: ['harbour'] }],
  ['other-project:decision-kestrel-colours', { title: 'The dashboards take the gateway palette', description: 'Another project that also speaks of a kestrel gateway.', type: 'decision', tags: ['palette'] }],
];
const document = fields => JSON.stringify({ title: 't', description: 'd', fields: {}, type: 'fact', status: 'actual', importance: 'low', 'human-attention': 'cleared', links: [], tags: [], ...fields });

try {
  const directory = scratch('haystack');
  const database = ownedDatabase('haystack');
  const port = await freePort(), base = `http://127.0.0.1:${port}`;
  const { token, sha256 } = newToken();
  // Two dimensions: one for texts about the kestrel gateway or a restart, one for the rest.
  const embedding = await embeddingStub('/embeddings', text => /kestrel|gateway|restart|reboot/i.test(text) ? [1, 0] : [0, 1]);
  const config = JSON.parse(readFileSync(EXAMPLE_CONFIG, 'utf8'));
  Object.assign(config, { listenPort: port, webRoot: null, authReloadMs: 100, database });
  Object.assign(config.auth, { cookieSecure: false, allowedHosts: ['127.0.0.1', 'localhost'], allowedOrigins: [base],
    users: [{ id: 'recorder', type: 'agent', displayName: 'Recorder', enabled: true, tokens: [{ id: 'default', hashFile: writePrivate(join(directory, 'recorder.sha'), `${sha256}\n`) }] }] });
  // A chunk with the document prefix before it has to fit one input of the embedding service.
  Object.assign(config.retrieval, { maxChunkBytes: 4096, embedding: { operationUrl: embedding, model: 'controlled-fixture', revision: 'immutable-fixture-v1',
    dimensions: 2, sendDimensions: true, documentPrefix: 'DOC:', queryPrefix: 'QUERY:', normalization: 'cosine', credentialFile: writePrivate(join(directory, 'model-key'), ''),
    deadlineMs: 5000, maxResponseBytes: 65536, maxBatch: 4, maxInputBytes: 8192, maxRequestBytes: 65536 } });
  writeFileSync(join(directory, 'config.json'), JSON.stringify(config));
  const executable = serverExecutable('haystack');
  await startServer('the Haystack server', executable, ['serve', join(directory, 'config.json')], /^haystack: ready$/m);

  const headers = { Accept: mediaType, 'Content-Type': mediaType, 'X-Haystack-Version': VERSION, Authorization: `Bearer ${token}` };
  const put = await codec('haystack', 'PutRequest'), result = await codec('haystack', 'PutResult');
  for (const [key, fields] of RECORDS) {
    const response = await fetch(`${base}/api/v1/put`, { method: 'POST', headers, body: put.encode({ key, document: { json: document(fields) }, expectedRevision: 0, requestId: requestId() }) });
    assert.equal(response.status, 200, `put ${key}`);
    assert.equal(response.headers.get('Content-Type'), mediaType);
    assert.equal(result.decode(new Uint8Array(await response.arrayBuffer())).key, key);
  }

  const session = await piSession({ prepare: agentDir => {
    writePrivate(join(agentDir, 'mcp.json'), JSON.stringify({ mcpServers: { haystack: { url: `${base}/mcp`, headers: { Authorization: `Bearer ${token}` }, exposure: 'deferred' } } }));
  } });
  // The records are embedded in the background: a ranking is whole once nothing is pending.
  const probe = HAYSTACK.plan(HAYSTACK_CASES.find(each => each.name === 'hybrid, the project').query).call;
  await until('every record is embedded', async () => (await session.call(probe.tool, probe.args)).structured?.structuredContent?.pending === '0' ? true : null);

  const cases = await recordCases(HAYSTACK, HAYSTACK_CASES, session);
  verifyHaystack(cases);
  writeFixture('haystack', executable, cases, []);
  console.log(await session.recall({ query: 'kestrel gateway', sources: ['haystack'], scope: 'all', limit: 2 }));
  assert.deepEqual(session.errors, []);
} finally {
  await finish();
}
