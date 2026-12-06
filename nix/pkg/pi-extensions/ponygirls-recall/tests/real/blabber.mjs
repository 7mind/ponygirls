// Records what the tool `blabber` of this repository's extension answers to the calls of recall's adapter, in a Pi
// session attached to a room of a real Blabber server of this repository, on messages posted here. Run through
// tests/real/record.sh.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { Accept } from '@ponygirls/blabber-api/blabber/api/Accept.js';
import { AgentInfo } from '@ponygirls/blabber-api/blabber/api/AgentInfo.js';
import { AttachRequest } from '@ponygirls/blabber-api/blabber/api/AttachRequest.js';
import { PostRequest } from '@ponygirls/blabber-api/blabber/api/PostRequest.js';
import { HttpBlabberClient } from '../../../ponygirls-blabber/src/http-client.ts';
import { readTokenFile } from '../../../ponygirls-blabber/src/settings.ts';
import { PRODUCTION_TIMING, systemScheduler } from '../../../ponygirls-blabber/src/timing.ts';
import { BLABBER } from '../../src/blabber.ts';
import { BLABBER_CASES, verifyBlabber } from '../remote-cases.mjs';
import { embeddingStub, finish, freePort, ownedDatabase, piSession, recordCases, scratch, serverExecutable, startServer, until, writeFixture, writePrivate } from './support.mjs';

const PILOT = resolve(import.meta.dirname, '../../../../../../blabber/scripts/pilot-server.sh');
const NEVER = new AbortController().signal;
/** The room the recording session is attached to, and another room of which its account is a member. */
const ROOM = 'recall-fixture', ELSEWHERE = 'recall-elsewhere';
/** The account of the session that asks, a person as in a deployment, and another person. */
const ASKING = 'pavel', OTHER = 'alice';

try {
  const directory = scratch('blabber');
  const state = join(directory, 'state');
  const database = ownedDatabase('blabber');
  const port = await freePort(), base = `http://127.0.0.1:${port}`;
  const pilot = (...args) => execFileSync(PILOT, args, { stdio: ['ignore', 'ignore', 'inherit'], timeout: 120_000 });
  pilot('init', state, '--listen', `127.0.0.1:${port}`, '--database-url', database.jdbcUrl, '--database-user', database.user, '--database-password-file', database.passwordFile);
  pilot('add-user', state, ASKING, '--name', 'Pavel');
  pilot('add-user', state, OTHER, '--name', 'Alice');
  // The configuration the script wrote serves lexical search only: an embedding service of this run adds the modes by
  // meaning. Two dimensions: one for texts about the kestrel gateway or a restart, one for the rest.
  const embedding = await embeddingStub('/embeddings', text => /kestrel|gateway|restart|reboot/i.test(text) ? [1, 0] : [0, 1]);
  const config = JSON.parse(readFileSync(join(state, 'config.json'), 'utf8'));
  Object.assign(config.retrieval, { maxChunkBytes: 4096, embedding: { operationUrl: embedding, model: 'controlled-fixture', revision: 'immutable-fixture-v1', dimensions: 2, sendDimensions: true,
    documentPrefix: 'DOC:', queryPrefix: 'QUERY:', normalization: 'cosine', credentialFile: writePrivate(join(directory, 'model-key'), ''),
    // The server holds the bounds against its largest request: a batch of chunks of control characters, each escaped as six bytes.
    deadlineMs: 5000, maxResponseBytes: 65536, maxBatch: 4, maxInputBytes: 8192, maxRequestBytes: 1048576 } });
  writePrivate(join(state, 'config.json'), JSON.stringify(config));
  const executable = serverExecutable('blabber');
  await startServer('the Blabber server', PILOT, ['run', state, '--server', executable], /^blabber: ready$/m);

  // The messages, posted as sessions of the two accounts post them: through the extension's own client.
  const client = account => new HttpBlabberClient({ endpoint: base, readToken: () => readTokenFile(join(state, 'tokens', `${account}.token`)), fetch: (input, init) => fetch(input, init),
    timing: PRODUCTION_TIMING, scheduler: systemScheduler });
  let posts = 0;
  const participant = async (account, room, nick) => {
    const key = `pi:recall-fixture-${account}-${room}`;
    const attached = await client(account).attach(new AttachRequest(room, key, new AgentInfo('', '', 'pi', key.slice(3), '', ''), nick, '', Accept.Room, undefined), NEVER);
    return { handle: attached.participant.handle, post: body => client(account).post(new PostRequest(room, key, [], body, undefined, `${key}-${++posts}`), NEVER) };
  };
  const alice = await participant(OTHER, ROOM, 'deploys');
  await alice.post('The kestrel gateway restart is done node by node, never the whole pool.');
  await alice.post('The harbour ledger is rebuilt tonight from the manifests of the day.');
  const earlier = await participant(ASKING, ROOM, 'earlier');
  await earlier.post('Remember: the queue is not drained by a kestrel gateway restart.');
  const elsewhere = await participant(OTHER, ELSEWHERE, 'palette');
  await participant(ASKING, ELSEWHERE, 'visitor');
  await elsewhere.post('The dashboards take the palette of the kestrel gateway.');

  const session = await piSession({ extensions: ['ponygirls-blabber'], prepare: agentDir => {
    writePrivate(join(agentDir, 'blabber.json'), JSON.stringify({ version: 1, endpoint: base, tokenFile: join(state, 'tokens', `${ASKING}.token`), allowInsecureHttp: false }));
  } });
  await session.session.prompt(`/blabber enable ${ROOM} as recorder`);
  assert.ok(session.session.getActiveToolNames().includes('blabber'), 'the session is attached and has the tool');
  // The messages are embedded in the background: a ranking is whole once nothing is pending. The search is one without
  // a mode: the tool takes a mode only after it has read which modes the server serves, which its first search does.
  const probe = BLABBER.plan(BLABBER_CASES.find(each => each.name === 'its own default').query).call;
  await until('every message is embedded', async () => {
    const outcome = await session.call(probe.tool, probe.args);
    if (process.env.RECALL_REAL_SHOW !== undefined) console.log(outcome.text);
    return !outcome.isError && !/not yet embedded/.test(outcome.text) ? true : null;
  });

  const cases = await recordCases(BLABBER, BLABBER_CASES, session);
  if (process.env.RECALL_REAL_SHOW !== undefined) for (const each of cases) console.log(`== ${each.name}\n${each.outcome === null ? 'not called' : each.outcome.text}\n${each.reads.map(read => read === null ? 'no read' : read.outcome.text).join('\n--\n')}`);
  verifyBlabber(cases);
  writeFixture('blabber', executable, cases);
  console.log(await session.recall({ query: 'kestrel gateway', sources: ['blabber'], limit: 3 }));
  assert.deepEqual(session.errors, []);
} finally {
  await finish();
}
