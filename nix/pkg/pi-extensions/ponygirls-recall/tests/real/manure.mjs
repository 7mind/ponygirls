// Records what the real Manure server of this repository answers to the calls of recall's adapter, through the
// repository's own stdio MCP client, on artifacts uploaded here. Run through tests/real/record.sh.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { MANURE } from '../../src/manure.ts';
import { FIXTURE_PROJECT, MANURE_CASES, verifyManure } from '../remote-cases.mjs';
import { embeddingStub, finish, newToken, ownedDatabase, piSession, recordCases, scratch, serverExecutable, startServer, until, writeFixture, writePrivate } from './support.mjs';

/**
 * The artifacts of the fixture: name, tags and project path. One is of another project that shares the others' words.
 * The words kestrel and gateway stand side by side in two names (one of them with the word palette) and apart in one.
 */
const ARTIFACTS = [
  ['Kestrel gateway rollout report', ['report', 'kestrel'], FIXTURE_PROJECT.repository.root],
  ['Gateway notes for the kestrel pool', ['notes'], FIXTURE_PROJECT.repository.root],
  ['Kestrel queue evidence log', ['evidence'], FIXTURE_PROJECT.repository.root],
  ['Harbour ledger dataset', ['dataset'], FIXTURE_PROJECT.repository.root],
  ['Kestrel gateway palette mockup', ['mockup'], '/fixture/checkouts/other-project'],
];

try {
  const directory = scratch('manure');
  const clients = process.env.RECALL_REAL_MANURE_CLIENTS;
  assert.ok(clients !== undefined, 'run through tests/real/record.sh, which builds the Manure clients');
  const { token, sha256 } = newToken();
  // Three dimensions: texts about the kestrel gateway lie one way, the rest another.
  const embedding = await embeddingStub('/v1/embeddings', text => /kestrel|gateway/i.test(text) ? [1, 0.125, 0] : [0.125, 1, 0.25]);
  mkdirSync(join(directory, 'data'), { mode: 0o700 });
  const config = {
    data_dir: join(directory, 'data'), api_origin: 'http://127.0.0.1:0', listen_address: '127.0.0.1', port: 0, content_mode: 'path', content_suffix: '', loopback_dev: true,
    chunk_bytes: 262144, sweep_interval_s: 3600, rate_limit_per_min: 10000, dashboard_dir: null, unlock_shell_dir: null, viewer_dir: null, native_mode: 'linked', posix_library: null,
    database: ownedDatabase('manure'),
    embedding: { operationUrl: embedding, model: 'fixture-model', revision: 'immutable-v1', dimensions: 3, sendDimensions: true, documentPrefix: 'doc: ', queryPrefix: 'query: ', normalization: 'cosine',
      credentialFile: writePrivate(join(directory, 'model-key'), ''), deadlineMs: 10000, maxResponseBytes: 65536, maxBatch: 8, maxInputBytes: 16384, maxRequestBytes: 65536,
      maxConcurrent: 2, maxQueued: 4, batchSize: 1, leaseSeconds: 3, pollIntervalMs: 500 },
    users: [{ id: 'recorder', type: 'agent', tokens: [{ id: 'primary', hashFile: writePrivate(join(directory, 'recorder.digest'), `${sha256}\n`) }] }],
  };
  const executable = serverExecutable('manure');
  const server = await startServer('the Manure server', executable, ['serve', writePrivate(join(directory, 'config.json'), JSON.stringify(config))], /^MANURE_READY .+$/m);
  const { apiOrigin } = JSON.parse(/^MANURE_READY (.+)$/m.exec(server.output())[1]);
  // The connection of the repository's own clients to this run's server: the token is this run's, in no file.
  const connection = { MANURE_URL: apiOrigin, MANURE_TOKEN: token, MANURE_CACHE_DIR: join(directory, 'cache'), MANURE_ALLOW_INSECURE_HTTP: '1' };

  ARTIFACTS.forEach(([name, tags, project], index) => {
    const file = join(directory, `artifact-${index}.txt`);
    writeFileSync(file, `Controlled content of the recall fixture: ${name}.\n`);
    execFileSync(join(clients, 'bin', 'manure'), ['upload', file, '--access', 'internal', '--name', name, ...tags.flatMap(tag => ['--tag', tag]), '--hostname', 'fixture-host', '--project-path', project, '--json'],
      { env: { ...process.env, ...connection }, stdio: ['ignore', 'ignore', 'inherit'], timeout: 60_000 });
  });

  const session = await piSession({ prepare: agentDir => {
    writePrivate(join(agentDir, 'mcp.json'), JSON.stringify({ mcpServers: { manure: { command: join(clients, 'bin', 'manure-mcp'), env: connection, exposure: 'deferred' } } }));
  } });
  // The artifacts are embedded in the background: a ranking is whole once all of them are in it and nothing is pending.
  const probe = MANURE.plan({ ...MANURE_CASES.find(each => each.name === 'hybrid, the project').query, scope: 'all', limit: 10 }).call;
  await until('every artifact is embedded', async () => {
    const page = (await session.call(probe.tool, probe.args)).structured?.structuredContent;
    return page?.pending_note === null && page.hits.length === ARTIFACTS.length ? true : null;
  });

  const cases = await recordCases(MANURE, MANURE_CASES, session);
  verifyManure(cases);
  writeFixture('manure', executable, cases, []);
  console.log(await session.recall({ query: 'kestrel gateway', sources: ['manure'], scope: 'all', limit: 2 }));
  assert.deepEqual(session.errors, []);
} finally {
  await finish();
}
