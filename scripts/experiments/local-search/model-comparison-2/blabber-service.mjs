// The Blabber server of the fixture, for as long as the comparison runs: the server of this repository on its own
// database of the disposable PostgreSQL cluster that `with-service-postgres` made for this process, with the accounts
// and the messages of blabber-content.mjs. Started through blabber-up.sh.
//
//   node blabber-service.mjs --run RUN_DIRECTORY --lifetime-seconds N
//
// The server is started as the unit's recording script starts one (nix/pkg/pi-extensions/ponygirls-recall/tests/real/
// blabber.mjs): blabber/scripts/pilot-server.sh init, add-user, run, with the values of blabber/docs/config.example.json,
// on the loopback address and a port that is free now. Two values differ from the example: `limits.postsPerMinute` is
// the server's largest, so that posting the content does not wait a minute after every twenty messages of one
// participant, and `retrieval.embedding`, which is the service that the environment names
// (RC2_EMBEDDING_OPERATION_URL, RC2_EMBEDDING_MANIFEST_URL, RC2_EMBEDDING_KEY_FILE: the path is passed to the server's
// configuration and the file is never opened here) or, without all three, null: lexical search only, as the
// deployment module renders a server without `blabber.retrieval.embedding`.
//
// The messages are posted through the extension's own client (of the packaged tree, MC2_BLABBER_EXTENSION), each by an
// agent session of its account with its nick. Afterwards the asking account is a member of every room of the content,
// and every session that posted has left: a room of the content has no active participant, and no nick is held.
// RUN/control-blabber/state.json (mode 600) is written once every message is stored and searchable (and, with an
// embedding service, embedded); the server stops when RUN/control-blabber/stop appears or the lifetime ends.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { join, resolve } from 'node:path';
import { ACCOUNTS, MESSAGES, ROOMS } from './blabber-content.mjs';

const USAGE = 'usage: node blabber-service.mjs --run RUN_DIRECTORY --lifetime-seconds N';
const PILOT = resolve(import.meta.dirname, '../../../../blabber/scripts/pilot-server.sh');
/** How long the server has to become ready, a message to be searchable and the server to end. */
const READY_MS = 180_000, POLL_MS = 200;
/** The server's own upper bound of limits.postsPerMinute (blabber/server, Config.scala). */
const POSTS_PER_MINUTE = 6000;
/** The nick under which the asking account joins a room of the content in which it posts nothing. */
const MEMBER_NICK = 'member';
const NEVER = new AbortController().signal;

function options(argv) {
  const values = {};
  for (let at = 0; at < argv.length; at += 2) {
    assert.ok(['--run', '--lifetime-seconds'].includes(argv[at]) && at + 1 < argv.length && values[argv[at]] === undefined, USAGE);
    values[argv[at]] = argv[at + 1];
  }
  assert.ok(values['--run'] !== undefined && /^[1-9][0-9]*$/u.test(values['--lifetime-seconds'] ?? ''), USAGE);
  return { run: values['--run'], lifetimeSeconds: Number(values['--lifetime-seconds']) };
}
const { run: RUN, lifetimeSeconds } = options(process.argv.slice(2));
const CONTROL = join(RUN, 'control-blabber');
const say = (text) => console.log(`${new Date().toISOString()} ${text}`);
const given = (name) => { const value = process.env[name]; assert.ok(value !== undefined && value !== '', `run through blabber-up.sh, which sets ${name}`); return value; };
const until = async (what, check, within = READY_MS) => {
  const deadline = performance.now() + within;
  for (;;) {
    const value = await check();
    if (value !== null) return value;
    assert.ok(performance.now() < deadline, `did not happen within ${within} ms: ${what}`);
    await new Promise((done) => setTimeout(done, POLL_MS));
  }
};
async function freePort() {
  const server = createServer();
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  const { port } = server.address();
  await new Promise((done) => server.close(done));
  return port;
}

const EXTENSION = given('MC2_BLABBER_EXTENSION');
const api = (name) => import(join(EXTENSION, '..', 'node_modules', '@ponygirls', 'blabber-api', 'blabber', 'api', `${name}.js`)).then((module) => module[name]);
const [Accept, AgentInfo, AttachRequest, DetachRequest, HistoryRequest, PostRequest, SearchMode, SearchRequest] =
  await Promise.all(['Accept', 'AgentInfo', 'AttachRequest', 'DetachRequest', 'HistoryRequest', 'PostRequest', 'SearchMode', 'SearchRequest'].map(api));
const { HttpBlabberClient } = await import(join(EXTENSION, 'src', 'http-client.ts'));
const { readTokenFile } = await import(join(EXTENSION, 'src', 'settings.ts'));
const { PRODUCTION_TIMING, systemScheduler } = await import(join(EXTENSION, 'src', 'timing.ts'));

const embeddingGiven = ['RC2_EMBEDDING_OPERATION_URL', 'RC2_EMBEDDING_MANIFEST_URL', 'RC2_EMBEDDING_KEY_FILE'].map((name) => process.env[name]);
const REAL_EMBEDDING = embeddingGiven.every((value) => value !== undefined && value !== '');
const [OPERATION_URL, MANIFEST_URL, KEY_FILE] = embeddingGiven;

const accounts = [ACCOUNTS.ASKING, ...ACCOUNTS.OTHERS];
const ASKING = ACCOUNTS.ASKING.id;
assert.equal(new Set(accounts.map((account) => account.id)).size, accounts.length, 'every account is named once');
for (const message of MESSAGES) {
  assert.ok(ROOMS.includes(message.room), `a message's room is one of ROOMS: ${message.room}`);
  assert.ok(accounts.some((account) => account.id === message.account), `a message's account is one of ACCOUNTS: ${message.account}`);
  assert.notEqual(message.nick, MEMBER_NICK, `the nick ${MEMBER_NICK} is the service's own`);
}

let server = null;
let stopping = false;
const stopServer = async () => {
  if (server === null || server.exited !== null) return;
  // The script passes TERM on to the server and waits for it.
  server.kill('SIGTERM');
  await until('the Blabber server ends', () => server.exited, 60_000).catch(() => { try { process.kill(-server.pid, 'SIGKILL'); } catch { /* it ended meanwhile */ } });
};
for (const signal of ['SIGTERM', 'SIGINT', 'SIGHUP']) process.on(signal, () => { stopping = true; });

let failed = false;
try {
  assert.ok(RUN.startsWith(`${given('XDG_RUNTIME_DIR')}/`) && existsSync(RUN), 'RUN is a directory under XDG_RUNTIME_DIR');
  mkdirSync(CONTROL, { recursive: true, mode: 0o700 });
  const state = join(RUN, 'blabber-state');
  const database = JSON.parse(given('PONYGIRLS_TEST_DATABASE_BLABBER'));
  const port = await freePort(), endpoint = `http://127.0.0.1:${port}`;
  const pilot = (...args) => execFileSync(PILOT, args, { stdio: ['ignore', 'ignore', 'inherit'], timeout: 120_000 });
  pilot('init', state, '--listen', `127.0.0.1:${port}`, '--database-url', database.jdbcUrl, '--database-user', database.user, '--database-password-file', database.passwordFile);
  for (const account of accounts) pilot('add-user', state, account.id, '--name', account.name);
  const tokenFile = (account) => join(state, 'tokens', `${account}.token`);

  const config = JSON.parse(readFileSync(join(state, 'config.json'), 'utf8'));
  config.limits.postsPerMinute = POSTS_PER_MINUTE;
  // The identity is the one the embedding service reports (its manifest); the bounds hold the server's largest
  // request, a batch of chunks of control characters, each escaped as six bytes.
  config.retrieval.embedding = REAL_EMBEDDING
    ? { operationUrl: OPERATION_URL, manifestUrl: MANIFEST_URL, credentialFile: KEY_FILE, deadlineMs: 15000, maxResponseBytes: 4194304, maxBatch: config.retrieval.batchSize,
      maxInputBytes: 2 * config.retrieval.maxChunkBytes, maxRequestBytes: 1048576 }
    : null;
  writeFileSync(join(state, 'config.json'), JSON.stringify(config), { mode: 0o600 });

  let output = '';
  // A process group of its own: a signal to this process's group reaches the server only through stopServer.
  server = spawn(PILOT, ['run', state, '--server', given('MC2_BLABBER_SERVER')], { stdio: ['ignore', 'pipe', 'pipe'], detached: true });
  server.exited = null;
  server.on('exit', (code, signal) => { server.exited = { code, signal }; });
  for (const stream of [server.stdout, server.stderr]) stream.on('data', (chunk) => { output = `${output}${chunk}`.slice(-8000); });
  try {
    await until('the Blabber server is ready', () => { assert.equal(server.exited, null, 'the Blabber server ended before it was ready'); return /^blabber: ready$/mu.test(output) ? true : null; });
  } catch (error) { throw new Error(`${error.message}\n${output.slice(-3000)}`); }
  say(`blabber: serving on the loopback address; embedding ${REAL_EMBEDDING ? 'the given service' : 'none (lexical search only)'}`);

  const client = (account) => new HttpBlabberClient({ endpoint, readToken: () => readTokenFile(tokenFile(account)), fetch: (input, init) => fetch(input, init), timing: PRODUCTION_TIMING, scheduler: systemScheduler });
  /** A request that the server asks to repeat later (rate-limited, unavailable) is repeated after the wait it states. */
  const patiently = async (request) => {
    for (;;) {
      try { return await request(); } catch (error) {
        if (error?.code !== 'rate-limited' && error?.code !== 'unavailable') throw error;
        await new Promise((done) => setTimeout(done, Math.min(Math.max(error.retryAfterMs ?? 1000, 1000), 61_000)));
      }
    }
  };
  /** The agent sessions that post, one per account, room and nick, attached at their first message. */
  const participants = new Map();
  const participant = async (account, room, nick) => {
    const name = `${account}/${room}/${nick}`;
    if (!participants.has(name)) {
      const sessionId = `mc2-fixture-${createHash('sha256').update(name).digest('hex').slice(0, 32)}`, sessionKey = `pi:${sessionId}`;
      await patiently(() => client(account).attach(new AttachRequest(room, sessionKey, new AgentInfo('', '', 'pi', sessionId, '', ''), nick, '', Accept.Room, undefined), NEVER));
      participants.set(name, { account, room, sessionKey });
    }
    return participants.get(name);
  };
  const posted = [];
  for (const [index, message] of MESSAGES.entries()) {
    const { sessionKey } = await participant(message.account, message.room, message.nick);
    const result = await patiently(() => client(message.account).post(new PostRequest(message.room, sessionKey, [], message.body, undefined, `mc2-fixture-${index}`), NEVER));
    posted.push({ room: message.room, seq: result.seq });
  }
  // Membership is a participant record, active or left: the asking account gets one in every room of the content.
  for (const room of ROOMS) if (![...participants.values()].some((each) => each.room === room && each.account === ASKING)) await participant(ASKING, room, MEMBER_NICK);
  for (const each of participants.values()) await patiently(() => client(each.account).detach(new DetachRequest(each.room, each.sessionKey, undefined), NEVER));
  say(`blabber: ${posted.length} messages posted to ${ROOMS.length} rooms by ${participants.size} sessions, which have left; ${ASKING} is a member of every room`);

  // Whole: the asking account reads every message in the history of its room, finds the last message of every room
  // by its own words, and, with an embedding service, no message of its rooms waits to be embedded.
  const asking = client(ASKING);
  for (const room of ROOMS) {
    const expected = posted.filter((each) => each.room === room).map((each) => each.seq);
    const seen = new Set();
    for (let before; ;) {
      const page = await patiently(() => asking.history(new HistoryRequest(room, before, undefined, 50, false), NEVER));
      for (const message of page.messages) seen.add(message.seq);
      if (page.messages.length === 0 || Math.min(...page.messages.map((message) => message.seq)) <= 1) break;
      before = Math.min(...page.messages.map((message) => message.seq));
    }
    assert.ok(expected.every((seq) => seen.has(seq)), `${ASKING} reads every message of room ${room}`);
    const last = MESSAGES.findLast((message) => message.room === room);
    if (last === undefined) continue;
    const words = last.body.split(/[^\p{L}\p{N}]+/u).filter((word) => word.length > 3).slice(0, 4).join(' ');
    if (words === '') continue;
    await until(`the last message of room ${room} is found by its words`, async () => {
      const result = await patiently(() => asking.search(new SearchRequest(words, SearchMode.Lexical, room, undefined, undefined, false, false, 0, 50), NEVER));
      return result.hits.some((hit) => hit.message.seq === expected.at(-1)) ? true : null;
    });
  }
  const capabilities = await asking.capabilities(NEVER);
  const modes = capabilities.modes.map((mode) => String(mode).toLowerCase());
  if (REAL_EMBEDDING) {
    assert.ok(capabilities.modes.includes(SearchMode.Hybrid), 'the server with an embedding service serves hybrid search');
    await until('every message is embedded', async () => {
      const result = await patiently(() => asking.search(new SearchRequest('fixture', SearchMode.Hybrid, undefined, undefined, undefined, false, false, 0, 1), NEVER));
      return result.pending === 0n ? true : null;
    });
    say('blabber: nothing pending');
  }

  const blabberJson = { version: 1, endpoint, tokenFile: tokenFile(ASKING), allowInsecureHttp: false };
  writeFileSync(join(CONTROL, 'state.json'), JSON.stringify({ endpoint, tokenFile: tokenFile(ASKING), account: ASKING, rooms: ROOMS, embedding: REAL_EMBEDDING ? 'given' : 'none', modes,
    blabberJson, counts: { messages: posted.length, rooms: ROOMS.length } }), { mode: 0o600 });
  say('ready: control-blabber/state.json written');

  const end = Date.now() + lifetimeSeconds * 1000;
  while (!stopping && Date.now() < end && !existsSync(join(CONTROL, 'stop'))) {
    assert.equal(server.exited, null, `the Blabber server ended by itself\n${output.slice(-3000)}`);
    await new Promise((done) => setTimeout(done, 300));
  }
  say('stopping');
} catch (error) {
  failed = true;
  say(`failed: ${error?.stack ?? error}`);
} finally {
  await stopServer();
  say('stopped');
}
process.exit(failed ? 1 : 0);
