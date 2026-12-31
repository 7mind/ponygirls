// Behavioral-Active/Blackbox: the native executable (BLABBER_SERVER_COMMAND) over loopback HTTP, on the owned
// fixture's database (BLABBER_NATIVE_DATABASE, bound by blabber/scripts/test-native.sh) as its role without superuser
// rights. The cases share one database and one server and run in order.
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { execFile, spawn } from 'node:child_process';
import { createHash, pbkdf2Sync, randomBytes } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { isDeepStrictEqual, promisify } from 'node:util';
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '@ponygirls/blabber-api/BaboonSharedRuntime.js';
import { Ack } from '@ponygirls/blabber-api/blabber/api/Ack.js';
import { AttachRequest } from '@ponygirls/blabber-api/blabber/api/AttachRequest.js';
import { AttachResult } from '@ponygirls/blabber-api/blabber/api/AttachResult.js';
import { Failure } from '@ponygirls/blabber-api/blabber/api/Failure.js';
import { Identity } from '@ponygirls/blabber-api/blabber/api/Identity.js';
import { PostRequest } from '@ponygirls/blabber-api/blabber/api/PostRequest.js';
import { PostResult } from '@ponygirls/blabber-api/blabber/api/PostResult.js';
import { PullRequest } from '@ponygirls/blabber-api/blabber/api/PullRequest.js';
import { PullResult } from '@ponygirls/blabber-api/blabber/api/PullResult.js';
import { RoomsResult } from '@ponygirls/blabber-api/blabber/api/RoomsResult.js';
import { RosterRequest } from '@ponygirls/blabber-api/blabber/api/RosterRequest.js';
import { RosterResult } from '@ponygirls/blabber-api/blabber/api/RosterResult.js';
import { SearchCapabilities } from '@ponygirls/blabber-api/blabber/api/SearchCapabilities.js';
import { SearchRequest } from '@ponygirls/blabber-api/blabber/api/SearchRequest.js';
import { SearchResult } from '@ponygirls/blabber-api/blabber/api/SearchResult.js';
import { decodeAccountResponse, encodeAccountRequest } from '../../../shared/account-web/account-ueba.js';
import { decodeModelsResponse } from '../../../shared/models-web/models-ueba.js';

const command = process.env.BLABBER_SERVER_COMMAND;
const database = JSON.parse(process.env.BLABBER_NATIVE_DATABASE);
const psql = path.join(process.env.PG_BIN, 'psql');
// The one contract version the server speaks; our clients always send it (rulings set 1, R10).
const Version = '0.2.0';
// The bound for a request-log line to arrive after its response: the HTTP answer and the child's stdout are
// independent channels.
const LogMs = 5000;
// The server's longest wait for a pull, set in its configuration (the production value, 25 s, is asserted by
// ConfigSuite on the example configuration). The disconnected pull asks for all of it.
const PullWaitMs = 8000;
// A disconnect is noticed when the connection's read ahead sees the end of input, not by a timer: the 499 must be
// logged within half the pull's wait. Without the notice the pull would end only at PullWaitMs, with status 200.
const ClosedPullBoundMs = PullWaitMs / 2;
// After a pull still running would have been woken (a post) and its deadline would have passed (PullWaitMs), the time
// its read (one short transaction) has to commit before the roster is read.
const SettleMs = 1000;
const ReadyMs = 30000;
const PollMs = 20;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

const target = new URL(database.jdbcUrl.slice('jdbc:'.length));
let work, config, port, server, exited, password;
const lines = [];
const tokens = { alice: randomBytes(32).toString('base64url'), bob: randomBytes(32).toString('base64url') };
// Alice's password (invented, 64 hexadecimal characters as the pilot tool mints them) and the server's one browser
// origin, its own over plain HTTP (cookie blabber-dev).
const alicePassword = randomBytes(32).toString('hex');
const origin = () => `http://127.0.0.1:${port}`;
/** The shared account code's password hash: pbkdf2-sha256$600000$<16-byte salt>$<32-byte key>, standard base64. */
function passwordHash(text) {
  const salt = randomBytes(16);
  return `pbkdf2-sha256$600000$${salt.toString('base64')}$${pbkdf2Sync(text, salt, 600000, 32, 'sha256').toString('base64')}`;
}

// psql reaches only the endpoint the runner validated: every connection value is in the connection string, and its
// environment is explicit, so no inherited libpq setting (PGHOSTADDR, PGSERVICE, a password or service file) applies.
async function sql(statement) {
  const connection = `host=${target.hostname} hostaddr=${target.hostname} port=${target.port} dbname=${target.pathname.slice(1)} user=${database.user}`;
  const { stdout } = await promisify(execFile)(psql, ['-X', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-d', connection, '-c', statement],
    { env: { HOME: work, PGPASSWORD: password } });
  return stdout.trim();
}
async function freePort() {
  const probe = net.createServer();
  await new Promise(resolve => probe.listen(0, '127.0.0.1', resolve));
  const { port } = probe.address();
  await new Promise(resolve => probe.close(resolve));
  return port;
}
async function until(what, deadline, check) {
  for (;;) {
    const value = await check();
    if (value !== undefined) return value;
    if (performance.now() > deadline) throw new Error(`not observed in time: ${what}`);
    await sleep(PollMs);
  }
}
const url = route => `http://127.0.0.1:${port}/api/${route}`;
// Use generated projections for the fixture's plain records, never as the HTTP representation.
const operations = {
  'v1/health': [null, Ack], 'v1/whoami': [null, Identity], 'v1/rooms': [null, RoomsResult],
  'v1/attach': [AttachRequest, AttachResult], 'v1/roster': [RosterRequest, RosterResult],
  'v1/post': [PostRequest, PostResult], 'v1/pull': [PullRequest, PullResult],
  'v1/capabilities': [null, SearchCapabilities], 'v1/search': [SearchRequest, SearchResult],
};
const encode = (type, record) => encodeUeba(type.binCodec(), type.jsonCodec().decode(BaboonCodecContext.Default, record));
const decode = (type, bytes) => type.jsonCodec().encode(BaboonCodecContext.Default, decodeUeba(type.binCodec(), bytes));
async function frame(contentType, stream) {
  assert.equal(contentType, UEBA_MEDIA_TYPE);
  const chunks = [];
  let length = 0;
  for await (const chunk of stream) {
    length += chunk.length;
    assert.ok(length <= 1024 * 1024, 'oversize fixture response');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks, length);
}
const bytesOf = response => frame(response.headers.get('content-type'), response.body);
async function call(route, user, body) {
  const [input, output] = operations[route];
  const headers = { accept: UEBA_MEDIA_TYPE, 'x-blabber-version': Version, ...(user ? { authorization: `Bearer ${tokens[user]}` } : {}) };
  const response = input === null ? await fetch(url(route), { headers })
    : await fetch(url(route), { method: 'POST', headers: { ...headers, 'content-type': UEBA_MEDIA_TYPE }, body: encode(input, body) });
  return { status: response.status, body: decode(response.ok ? output : Failure, await bytesOf(response)) };
}
async function login(passwordText) {
  const path = '/api/account/v1/login';
  const response = await fetch(origin() + path, { method: 'POST', headers: { accept: UEBA_MEDIA_TYPE, 'content-type': UEBA_MEDIA_TYPE, origin: origin() },
    body: encodeAccountRequest('POST', path, { login: 'alice', password: passwordText }) });
  const body = await bytesOf(response);
  decodeAccountResponse('POST', path, response.status, body);
  return { status: response.status, body, cookie: response.headers.getSetCookie().map(line => line.split(';')[0]).find(pair => pair.startsWith('blabber-dev=')) };
}
async function ok(route, user, body) {
  const response = await call(route, user, body);
  assert.equal(response.status, 200, `${route}: status ${response.status}, code ${response.body?.code ?? null}`);
  return response.body;
}
const agent = session => ({ username: '', hostname: '', harness: 'pi', sessionId: session, model: '', effort: '' });
const attach = (session, nick) => ({ room: 'deploy-sync', sessionKey: `pi:${session}`, agent: agent(session), nick, about: '', accept: 'Room', topic: null });
const pull = (session, after, waitMs) => ({ room: 'deploy-sync', sessionKey: `pi:${session}`, after, limit: 50, waitMs, activity: 'Busy' });
async function participant(handle) {
  const roster = await ok('v1/roster', 'alice', { room: 'deploy-sync' });
  const found = roster.participants.find(p => p.handle === handle);
  assert.ok(found, `${handle} in the roster`);
  return found;
}
const events = () => lines.filter(line => line.startsWith('{')).map(line => JSON.parse(line));
const logged = (what, route, count) => until(what, performance.now() + LogMs, () => {
  const found = events().filter(event => event.route === route);
  return found.length >= count ? found : undefined;
});

before(async () => {
  work = await mkdtemp(path.join(os.tmpdir(), 'blabber-native-'));
  password = (await readFile(database.passwordFile, 'utf8')).replace(/\n$/, '');
  port = await freePort();
  const users = [];
  // alice: a person's account with a login and the administrator flag, whose token is still an ordinary agent credential;
  // bob: a service account.
  const passwordHashFile = path.join(work, 'alice.pbkdf2');
  await writeFile(passwordHashFile, passwordHash(alicePassword) + '\n', { mode: 0o600 });
  const accounts = { alice: { type: 'human', admin: true, login: 'alice', passwordHashFile }, bob: { type: 'agent', admin: false, login: null, passwordHashFile: null } };
  for (const [id, token] of Object.entries(tokens)) {
    const hashFile = path.join(work, `${id}.sha256`);
    await writeFile(hashFile, createHash('sha256').update(token, 'ascii').digest('hex') + '\n', { mode: 0o600 });
    users.push({ id, ...accounts[id], displayName: id, enabled: true, tokens: [{ id: 'native', hashFile }] });
  }
  config = path.join(work, 'config.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, maxConnections: 64, webRoot: null,
    database: { jdbcUrl: database.jdbcUrl, user: database.user, passwordFile: database.passwordFile, limits: database.limits },
    auth: { users, reinstatedIds: [], cookieSecure: true, allowedHosts: ['127.0.0.1'], allowedOrigins: [origin()], insecureHttpOrigins: [origin()],
      accounts: { enabled: false, keyFile: null, signup: { enabled: false, requireApproval: true, maxUsers: 100 }, enrollment: { enabled: false, ttlSeconds: 86400 },
        issuer: null, reservedUsernames: [] } },
    authReloadMs: 1000,
    limits: { bodyBytes: 8192, recipients: 16, participantsPerRoom: 64, postsPerMinute: 20, duplicateWindowMs: 60000,
      pullMaxWaitMs: PullWaitMs, pullMaxLimit: 50, historyMaxLimit: 100 },
    live: { socketsPerAccount: 32, socketsPerSession: 8, frameBytes: 1024, queuedFrames: 64, queuedBytes: 65536 },
    presenceWindowMs: 60000,
    retention: { defaultDays: 30, sweepIntervalMs: 3600000 },
    administrators: { othersDirect: false },
    indexing: { defaultEnabled: true, allowOptIn: false, allowOptOut: false },
    retrieval: { maxChunkBytes: 8192, embedding: null, maxConcurrent: 2, maxQueued: 8, batchSize: 4, leaseSeconds: 120, pollIntervalMs: 500 },
  }), { mode: 0o600 });
});

after(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    server.kill('SIGTERM');
    await exited;
  }
  if (work) await rm(work, { recursive: true, force: true });
});

describe('the native server', () => {
  it('applies its migrations on the fixture database as a role without superuser rights', async () => {
    assert.equal(await sql('SELECT rolsuper FROM pg_roles WHERE rolname = current_user'), 'f');
    assert.equal(await sql("SELECT to_regclass('public.participants') IS NULL"), 't');
    await promisify(execFile)(command, ['migrate', config]);
    const serviceLedger = () => sql("SELECT row_to_json(m)::text FROM ponygirls_runtime_migrations m WHERE namespace = 'blabber' ORDER BY version");
    const applied = await serviceLedger();
    assert.ok(applied);
    await promisify(execFile)(command, ['migrate', config]);
    assert.equal(await serviceLedger(), applied);
    assert.equal(await sql("SELECT to_regclass('public.participants') IS NOT NULL"), 't');
    // The search index's tables: the shared retrieval library applied its own migrations as this role (its ledger has
    // entries; which versions they are is the library's matter).
    assert.equal(await sql('SELECT count(*) > 0 FROM pony_retrieval_migrations'), 't');
  });

  it('serves: health is open, an operation without a valid token is refused, one with a token is answered', async () => {
    server = spawn(command, ['serve', config], { stdio: ['ignore', 'pipe', 'pipe'] });
    exited = new Promise(resolve => server.once('exit', resolve));
    let pending = '';
    server.stdout.setEncoding('utf8').on('data', chunk => {
      pending += chunk;
      const complete = pending.split('\n');
      pending = complete.pop();
      lines.push(...complete);
    });
    let errors = '';
    server.stderr.setEncoding('utf8').on('data', chunk => { errors += chunk; });
    await until('blabber: ready', performance.now() + ReadyMs, () => {
      if (server.exitCode !== null || server.signalCode !== null) throw new Error(`the server exited (${server.exitCode ?? server.signalCode}): ${errors}`);
      return lines.includes('blabber: ready') ? true : undefined;
    });
    const health = await call('v1/health');
    assert.deepEqual([health.status, isDeepStrictEqual(health.body, { ok: true })], [200, true]);
    assert.equal((await call('v1/whoami')).status, 401);
    tokens.mallory = randomBytes(32).toString('base64url');
    assert.equal((await call('v1/whoami', 'mallory')).status, 401);
    const identity = await ok('v1/whoami', 'alice');
    assert.deepEqual([identity.userId, identity.userType, identity.tokenId, identity.browser, identity.admin], ['alice', 'human', 'native', false, false]);
    // The limits it enforces (ruling R26): the configured ones, and the fixed rules of about and topic.
    assert.ok(isDeepStrictEqual(identity.limits, { bodyBytes: 8192, recipients: 16, postsPerMinute: 20, duplicateWindowMs: 60000, participantsPerRoom: 64,
      aboutChars: 200, topicChars: 200, pullLimit: 50, pullWaitMs: PullWaitMs, historyLimit: 100 }), 'the configured limits');
    const whoami = await logged('the three whoami requests are logged', 'whoami', 3);
    assert.deepEqual(whoami.map(event => [event.status, event.userId ?? null, event.tokenId ?? null]), [[401, null, null], [401, null, null], [200, 'alice', 'native']]);
  });

  it('refuses old discovery and JSON attach before writing a room', async () => {
    const old = await fetch(url('versions'), { headers: { accept: 'application/json' } });
    const body = JSON.stringify(attach('legacy', 'old'));
    const headers = { accept: UEBA_MEDIA_TYPE, authorization: `Bearer ${tokens.alice}` };
    const legacy = await fetch(url('v1/attach'), { method: 'POST', headers: { ...headers, 'content-type': 'application/json' }, body });
    for (const [response, expected] of [[old, 406], [legacy, 415]]) {
      assert.deepEqual([response.status, response.headers.get('cache-control'), (await response.arrayBuffer()).byteLength], [expected, 'no-store', 0]);
    }
    const disguised = await fetch(url('v1/attach'), { method: 'POST', headers: { ...headers, 'content-type': UEBA_MEDIA_TYPE }, body });
    assert.deepEqual([disguised.status, decode(Failure, await bytesOf(disguised)).code], [400, 'invalid']);
    assert.deepEqual((await ok('v1/rooms', 'alice')).rooms, []);
  });

  // The live socket is for browser sessions: a bearer caller is refused before the upgrade.
  it('refuses the live socket to a bearer caller before the upgrade', async () => {
    const response = await new Promise((resolve, reject) => {
      const request = http.request({ host: '127.0.0.1', port, path: '/api/v1/live', headers: {
        'x-blabber-version': Version, authorization: `Bearer ${tokens.alice}`, origin: origin(),
        connection: 'Upgrade', upgrade: 'websocket', 'sec-websocket-key': randomBytes(16).toString('base64'), 'sec-websocket-version': '13' } });
      request.once('upgrade', (_, socket) => { socket.destroy(); reject(new Error('the server switched protocols')); });
      request.once('response', resolve);
      request.once('error', reject);
      request.end();
    });
    const refusal = decode(Failure, await frame(response.headers['content-type'], response));
    assert.deepEqual([response.statusCode, refusal.code, refusal.reason, refusal.message === 'this operation needs a browser session'], [403, 'forbidden', null, true]);
    const [event] = await logged('the refused upgrade is logged', 'live', 1);
    assert.deepEqual([event.status, event.userId ?? null], [403, null]);
  });

  // Design 4.10's acceptance, on the account plane: a person signs in with the password (PBKDF2 under native image) and
  // the session is the administrator's; the person's token offered as the password is refused as a wrong password is;
  // a bearer token on the account plane is unauthorized.
  it('signs a person in with a password; the token as a password is refused like a wrong one; a bearer token is no account credential', async () => {
    const signed = await login(alicePassword);
    assert.equal(signed.status, 200);
    assert.ok(signed.cookie !== undefined && signed.cookie !== 'blabber-dev=', 'a session cookie');
    const who = await fetch(url('v1/whoami'), { headers: { accept: UEBA_MEDIA_TYPE, 'x-blabber-version': Version, cookie: signed.cookie, origin: origin() } });
    const identity = decode(Identity, await bytesOf(who));
    assert.deepEqual([who.status, identity.userId, identity.browser, identity.admin, identity.tokenId.startsWith('session-')], [200, 'alice', true, true, true]);
    const asToken = await login(tokens.alice);
    const wrong = await login(randomBytes(32).toString('hex'));
    // Compared without printing them: the bodies are equal, and the token as a password sets no cookie.
    assert.deepEqual([asToken.status, asToken.body.equals(wrong.body), asToken.cookie === undefined], [wrong.status, true, true]);
    assert.equal(wrong.status, 401);
    const bearer = await fetch(`${origin()}/api/account/v1`, { headers: { accept: UEBA_MEDIA_TYPE, authorization: `Bearer ${tokens.alice}`, origin: origin() } });
    assert.equal(bearer.status, 401);
    decodeAccountResponse('GET', '/api/account/v1', bearer.status, await bytesOf(bearer));
  });

  // The dashboard's Models view under native image: the shared plane behind the server's own admission, on a server
  // without an embedding endpoint (this run's configuration). The view's module sends the session's cookie and Accept,
  // and nothing else: no actor, no origin, no version. What a server with an endpoint records is the JVM suites'
  // subject (PostgresModelsMountSuite, PostgresMainSuite) and the integration driver's.
  it('under native image, answers the Models view to a browser session that sends no actor: no embedding configured, no index, an hour in which nothing was recorded, and nothing stored; a bearer token is forbidden and nobody unauthorized', async () => {
    const signed = await login(alicePassword);
    const cookie = signed.cookie;
    assert.ok(signed.status === 200 && cookie !== undefined && cookie !== 'blabber-dev=', 'a session cookie');
    const view = async (resource, credential) => {
      const path = `/api/models/v1${resource}`;
      const response = await fetch(origin() + path, { headers: { accept: UEBA_MEDIA_TYPE, ...credential } });
      return { status: response.status, body: decodeModelsResponse(path, response.status, await bytesOf(response)), caching: response.headers.get('cache-control'),
        renewed: response.headers.getSetCookie().some(line => line.startsWith(`${cookie};`)) };
    };
    const summary = await view('', { cookie });
    assert.deepEqual([summary.status, summary.body.version, summary.body.embedding, summary.body.index, summary.caching, summary.renewed], [200, 1, null, null, 'no-store', true]);
    const hour = await view('/history/1h', { cookie });
    assert.deepEqual([hour.status, hour.body.range, hour.body.covered.length, hour.body.covered.some(minutes => minutes !== 0), hour.body.calls], [200, '1h', 60, false, []]);
    const bearer = await view('', { authorization: `Bearer ${tokens.alice}` });
    assert.deepEqual([bearer.status, bearer.body.code, bearer.body.message === 'this operation needs a browser session', bearer.renewed], [403, 'forbidden', true, false]);
    const nobody = await view('', {});
    assert.deepEqual([nobody.status, nobody.body.code], [401, 'unauthorized']);
    const requests = await logged('the four requests of the view are logged', 'models', 4);
    assert.deepEqual(requests.map(event => [event.status, event.userId ?? null]), [[200, 'alice'], [200, 'alice'], [403, null], [401, null]]);
    assert.equal(await sql('SELECT (SELECT count(*) FROM pony_retrieval_model_minutes) + (SELECT count(*) FROM pony_retrieval_model_hours)'), '0');
  });

  // What this case shows under native image: the client's disconnect reaches the pull's handler through the proxied
  // listener sockets (an early 499, attributable to this pull alone), and afterwards no pull of that session reads (the
  // roster's record of it stays as the pull left it, through a waking post and past the pull's deadline) or logs.
  // That a cancelled pull releases its waiter (room subscription, timer, transaction) is the JVM suites' subject:
  // PullContract "a cancelled pull leaves no subscriber, no timer and no open transaction behind" (in-memory store and
  // PostgreSQL) and EmberSuite "a client that disconnects from a long poll leaves no waiter behind, without the pull's
  // time passing" (the same listener wrapper as Main). The server has no surface that shows its waiters from outside.
  it('under native image, a pull whose client closes the connection is logged with 499 before its wait ends, and no pull of that session reads or logs afterwards', async t => {
    await ok('v1/attach', 'alice', attach('a1', 'api'));
    const attached = await ok('v1/attach', 'bob', attach('b1', 'reviewer'));
    const handle = attached.participant.handle;
    assert.equal(attached.participant.activity, 'Unknown');
    const body = encode(PullRequest, pull('b1', attached.cursor, PullWaitMs));
    const socket = net.connect(port, '127.0.0.1');
    await new Promise((resolve, reject) => socket.once('connect', resolve).once('error', reject));
    let answered = '';
    socket.on('data', chunk => { answered += chunk; });
    const sent = performance.now();
    socket.write(Buffer.concat([Buffer.from(`POST /api/v1/pull HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Blabber-Version: ${Version}\r\n`
      + `Authorization: Bearer ${tokens.bob}\r\nAccept: ${UEBA_MEDIA_TYPE}\r\nContent-Type: ${UEBA_MEDIA_TYPE}\r\nContent-Length: ${body.length}\r\n\r\n`), body]));
    // The pull's first read records the activity it reports (Busy) and the time: the pull has read and found nothing.
    const read = await until('the pull has read', sent + PullWaitMs, async () => {
      const seen = await participant(handle);
      return seen.activity === 'Busy' ? seen : undefined;
    });
    assert.equal(answered, '');
    socket.destroy();
    const disconnected = performance.now();
    const closed = await until('the pull is logged as closed by its client', sent + PullWaitMs,
      () => events().find(event => event.route === 'pull'));
    t.diagnostic(`pull logged ${closed.status} after ${closed.durationMs} ms (bound ${ClosedPullBoundMs}), seen ${Math.round(performance.now() - disconnected)} ms after the disconnect`);
    assert.equal(closed.status, 499);
    assert.ok(closed.durationMs <= ClosedPullBoundMs, `the closed pull took ${closed.durationMs} ms`);
    // A pull of this session still running would read again when this post wakes it and at its deadline, and record
    // the time of that read; it would log when it ended.
    await ok('v1/post', 'alice', { room: 'deploy-sync', sessionKey: 'pi:a1', to: [], body: 'wake', replyTo: null, requestId: 'wake-1' });
    await sleep(Math.max(0, sent + PullWaitMs + SettleMs - performance.now()));
    const later = await participant(handle);
    assert.deepEqual([later.lastSeenAt, later.ackedSeq], [read.lastSeenAt, read.ackedSeq]);
    assert.deepEqual(events().filter(event => event.route === 'pull').map(event => event.status), [499]);
    // The control: a pull that does read changes what the roster shows, and is logged.
    const pulled = await ok('v1/pull', 'bob', pull('b1', attached.cursor, 0));
    assert.deepEqual([pulled.messages.length, pulled.messages[0]?.body === 'wake'], [1, true]);
    assert.notEqual((await participant(handle)).lastSeenAt, read.lastSeenAt);
    const pulls = await logged('the control pull is logged', 'pull', 2);
    assert.deepEqual(pulls.map(event => [event.status, event.userId ?? null]), [[499, null], [200, 'bob']]);
  });

  it('stores and shows the activities of ruling R24, and a refusal carries its reason (R27) or a null one', async () => {
    await ok('v1/pull', 'bob', { ...pull('b1', 0, 0), activity: 'IdleBudgetSpent' });
    assert.equal((await participant('bob/reviewer')).activity, 'IdleBudgetSpent');
    const posted = await ok('v1/post', 'alice', { room: 'deploy-sync', sessionKey: 'pi:a1', to: ['bob/reviewer'], body: 'twice', replyTo: null, requestId: 'twice-1' });
    assert.deepEqual(posted.recipients, [{ handle: 'bob/reviewer', outlook: 'BudgetSpent' }]);
    const duplicate = await call('v1/post', 'alice', { room: 'deploy-sync', sessionKey: 'pi:a1', to: [], body: 'twice', replyTo: null, requestId: 'twice-2' });
    assert.deepEqual([duplicate.status, duplicate.body.code, duplicate.body.reason], [409, 'conflict', 'duplicate-body']);
    const stranger = await call('v1/post', 'bob', { room: 'deploy-sync', sessionKey: 'pi:nobody', to: [], body: 'x', replyTo: null, requestId: 'x-1' });
    assert.deepEqual([stranger.status, Object.keys(stranger.body).sort(), stranger.body.reason], [403, ['code', 'message', 'reason'], null]);
  });

  // Search under native image: the shared retrieval library's projection in the post's transaction and its lexical query.
  it('finds a posted message by a word of it, with a bearer token, and offers lexical search only without an embedding endpoint', async () => {
    assert.ok(isDeepStrictEqual(await ok('v1/capabilities', 'bob'), { modes: ['Lexical'], directModes: ['Lexical'] }), 'lexical capabilities only');
    const request = { query: 'wake', mode: 'Lexical', room: null, direct: null, sender: null, includeArchived: false, othersDirect: false, offset: 0, limit: 10 };
    const found = await ok('v1/search', 'bob', request);
    assert.deepEqual(found.hits.map(hit => [hit.message.body === 'wake', hit.chunkStart, hit.chunkEnd]), [[true, 0, 4]]);
    assert.deepEqual([String(found.total), String(found.pending), found.countScope, found.rankingLimit], ['1', '0', 'ExactMatches', null]);
    const semantic = await call('v1/search', 'bob', { ...request, mode: 'Semantic' });
    assert.deepEqual([semantic.status, semantic.body.code, semantic.body.reason, semantic.body.message === 'semantic retrieval is not configured; lexical-only capability'],
      [503, 'unavailable', null, true]);
    const [event] = await logged('the search is logged', 'search', 1);
    assert.deepEqual([event.status, event.userId], [200, 'bob']);
    assert.ok(!lines.some(line => line.includes('wake') && line.startsWith('{')), 'no request-log line holds a message body');
  });

  // The web root under native image: read once at the start (by paths, without following links), then served from memory
  // with the page's headers. A second server on the same database, after the first one's cases, with a web root.
  it('under native image, a server with a web root serves its index page and a hashed asset with the page\'s headers', async () => {
    const root = path.join(work, 'web');
    const index = '<!doctype html><title>Blabber</title>';
    const asset = 'export const bundle = 1;';
    await mkdir(path.join(root, 'assets'), { recursive: true });
    await writeFile(path.join(root, 'index.html'), index);
    await writeFile(path.join(root, 'assets', 'index-CU165U6v.js'), asset);
    const pagePort = await freePort();
    const pageConfig = path.join(work, 'config-web.json');
    const configured = JSON.parse(await readFile(config, 'utf8'));
    await writeFile(pageConfig, JSON.stringify({ ...configured, listenPort: pagePort, webRoot: root,
      auth: { ...configured.auth, allowedOrigins: [`http://127.0.0.1:${pagePort}`], insecureHttpOrigins: [`http://127.0.0.1:${pagePort}`] } }), { mode: 0o600 });
    const pageServer = spawn(command, ['serve', pageConfig], { stdio: ['ignore', 'pipe', 'pipe'] });
    const pageExited = new Promise(resolve => pageServer.once('exit', resolve));
    try {
      let output = '', errors = '';
      pageServer.stdout.setEncoding('utf8').on('data', chunk => { output += chunk; });
      pageServer.stderr.setEncoding('utf8').on('data', chunk => { errors += chunk; });
      await until('blabber: ready (web root)', performance.now() + ReadyMs, () => {
        if (pageServer.exitCode !== null || pageServer.signalCode !== null) throw new Error(`the server exited (${pageServer.exitCode ?? pageServer.signalCode}): ${errors}`);
        return output.split('\n').includes('blabber: ready') ? true : undefined;
      });
      const csp = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; "
        + "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
      const pageHeaders = headers => [headers.get('content-security-policy'), headers.get('x-content-type-options'), headers.get('x-frame-options'),
        headers.get('referrer-policy')];
      const page = await fetch(`http://127.0.0.1:${pagePort}/`);
      assert.deepEqual([page.status, await page.text(), page.headers.get('content-type'), page.headers.get('cache-control'), page.headers.get('etag')],
        [200, index, 'text/html', 'no-store', null]);
      assert.deepEqual(pageHeaders(page.headers), [csp, 'nosniff', 'DENY', 'no-referrer']);
      const bundle = await fetch(`http://127.0.0.1:${pagePort}/assets/index-CU165U6v.js`);
      const tag = `"${createHash('sha256').update(asset).digest('hex')}"`;
      assert.deepEqual([bundle.status, await bundle.text(), bundle.headers.get('content-type'), bundle.headers.get('cache-control'), bundle.headers.get('etag')],
        [200, asset, 'application/javascript', 'public, max-age=31536000, immutable', tag]);
      assert.deepEqual(pageHeaders(bundle.headers), [csp, 'nosniff', 'DENY', 'no-referrer']);
      const missing = await fetch(`http://127.0.0.1:${pagePort}/missing.js`);
      assert.deepEqual([missing.status, decode(Failure, await bytesOf(missing)).message], [404, 'no such file']);
      assert.deepEqual(pageHeaders(missing.headers), [csp, 'nosniff', 'DENY', 'no-referrer']);
    } finally {
      if (pageServer.exitCode === null && pageServer.signalCode === null) pageServer.kill('SIGTERM');
      await pageExited;
    }
  });
});
