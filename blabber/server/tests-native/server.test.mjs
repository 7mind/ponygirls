// Behavioral-Active/Blackbox: the native executable (BLABBER_SERVER_COMMAND) over loopback HTTP, on the owned
// fixture's database (BLABBER_NATIVE_DATABASE, bound by blabber/scripts/test-native.sh) as its role without superuser
// rights. The cases share one database and one server and run in order.
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { execFile, spawn } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';

const command = process.env.BLABBER_SERVER_COMMAND;
const database = JSON.parse(process.env.BLABBER_NATIVE_DATABASE);
const psql = path.join(process.env.PG_BIN, 'psql');
// The server's longest wait for a pull, set in its configuration (the production value, 25 s, is asserted by
// ConfigSuite on the example configuration). The disconnected pull asks for all of it.
const PullWaitMs = 8000;
// A disconnect is noticed when the connection's read ahead sees the end of input, not by a timer: the 499 must be
// logged within half the pull's wait. Without the notice the pull would end only at PullWaitMs, with status 200.
const ClosedPullBoundMs = PullWaitMs / 2;
// After a waiter would have been woken (a post) and its timer would have fired (PullWaitMs), the time its read (one
// short transaction) has to commit before the roster is read.
const SettleMs = 1000;
const ReadyMs = 30000;
const PollMs = 20;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

const target = new URL(database.jdbcUrl.slice('jdbc:'.length));
let work, config, port, server, exited, password;
const lines = [];
const tokens = { alice: randomBytes(32).toString('base64url'), bob: randomBytes(32).toString('base64url') };

async function sql(statement) {
  const { stdout } = await promisify(execFile)(psql, ['-X', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', target.hostname, '-p', target.port,
    '-U', database.user, '-d', target.pathname.slice(1), '-c', statement], { env: { ...process.env, PGPASSWORD: password } });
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
async function call(route, user, body) {
  const headers = user ? { authorization: `Bearer ${tokens[user]}` } : {};
  const response = body === undefined ? await fetch(url(route), { headers })
    : await fetch(url(route), { method: 'POST', headers: { ...headers, 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return { status: response.status, body: await response.json() };
}
async function ok(route, user, body) {
  const response = await call(route, user, body);
  assert.equal(response.status, 200, `${route}: ${JSON.stringify(response.body)}`);
  return response.body;
}
const agent = session => ({ username: '', hostname: '', harness: 'pi', sessionId: session, model: '', effort: '' });
const attach = (session, nick) => ({ room: 'deploy-sync', sessionKey: `pi:${session}`, agent: agent(session), nick, about: '', accept: 'Room', topic: null });
const pull = (session, after, waitMs) => ({ room: 'deploy-sync', sessionKey: `pi:${session}`, after, limit: 50, waitMs, activity: 'Idle' });
async function participant(handle) {
  const roster = await ok('v1/roster', 'alice', { room: 'deploy-sync' });
  const found = roster.participants.find(p => p.handle === handle);
  assert.ok(found, `${handle} in the roster`);
  return found;
}
const events = () => lines.filter(line => line.startsWith('{')).map(line => JSON.parse(line));

before(async () => {
  work = await mkdtemp(path.join(os.tmpdir(), 'blabber-native-'));
  password = (await readFile(database.passwordFile, 'utf8')).replace(/\n$/, '');
  port = await freePort();
  const users = [];
  for (const [id, token] of Object.entries(tokens)) {
    const hashFile = path.join(work, `${id}.sha256`);
    await writeFile(hashFile, createHash('sha256').update(token, 'ascii').digest('hex') + '\n', { mode: 0o600 });
    users.push({ id, type: 'agent', displayName: id, admin: false, enabled: true, tokens: [{ id: 'native', hashFile }] });
  }
  config = path.join(work, 'config.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, maxConnections: 64,
    database: { jdbcUrl: database.jdbcUrl, user: database.user, passwordFile: database.passwordFile, limits: database.limits },
    auth: { users },
    limits: { bodyBytes: 8192, recipients: 16, participantsPerRoom: 64, postsPerMinute: 20, duplicateWindowMs: 60000,
      pullMaxWaitMs: PullWaitMs, pullMaxLimit: 50, historyMaxLimit: 100 },
    presenceWindowMs: 60000,
    retention: { defaultDays: 30, sweepIntervalMs: 3600000 },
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
    assert.equal(await sql("SELECT string_agg(version || ':' || name, ',' ORDER BY version) FROM ponygirls_runtime_migrations WHERE namespace = 'blabber'"),
      '1:0001-initial');
    assert.equal(await sql("SELECT to_regclass('public.participants') IS NOT NULL"), 't');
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
    assert.deepEqual(await call('v1/health'), { status: 200, body: { ok: true } });
    assert.equal((await call('v1/whoami')).status, 401);
    tokens.mallory = randomBytes(32).toString('base64url');
    assert.equal((await call('v1/whoami', 'mallory')).status, 401);
    const identity = await ok('v1/whoami', 'alice');
    assert.deepEqual([identity.userId, identity.userType, identity.admin], ['alice', 'agent', false]);
    const logged = events().filter(event => event.route === 'whoami').map(event => [event.status, event.userId ?? null]);
    assert.deepEqual(logged, [[401, null], [401, null], [200, 'alice']]);
  });

  it('logs a pull whose client closes the connection with status 499 before its wait ends, and leaves no waiter', async t => {
    await ok('v1/attach', 'alice', attach('a1', 'api'));
    const attached = await ok('v1/attach', 'bob', attach('b1', 'reviewer'));
    const handle = attached.participant.handle;
    const attachedSeen = attached.participant.lastSeenAt;
    assert.ok(attachedSeen);
    const body = Buffer.from(JSON.stringify(pull('b1', attached.cursor, PullWaitMs)));
    const socket = net.connect(port, '127.0.0.1');
    await new Promise((resolve, reject) => socket.once('connect', resolve).once('error', reject));
    let answered = '';
    socket.on('data', chunk => { answered += chunk; });
    const sent = performance.now();
    socket.write(Buffer.concat([Buffer.from(`POST /api/v1/pull HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer ${tokens.bob}\r\n`
      + `Content-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n`), body]));
    // The pull's read records the participant as seen: from then on it waits.
    const waiting = await until('the pull has read and waits', sent + PullWaitMs, async () => {
      const seen = (await participant(handle)).lastSeenAt;
      return seen !== attachedSeen ? seen : undefined;
    });
    assert.equal(answered, '');
    socket.destroy();
    const disconnected = performance.now();
    const closed = await until('the pull is logged as closed by its client', sent + PullWaitMs,
      () => events().find(event => event.route === 'pull'));
    t.diagnostic(`pull logged ${closed.status} after ${closed.durationMs} ms (bound ${ClosedPullBoundMs}), seen ${Math.round(performance.now() - disconnected)} ms after the disconnect`);
    assert.equal(closed.status, 499);
    assert.ok(closed.durationMs <= ClosedPullBoundMs, `the closed pull took ${closed.durationMs} ms`);
    // A waiter left behind would be woken by this post and by its timer, and its read would record Bob as seen again.
    await ok('v1/post', 'alice', { room: 'deploy-sync', sessionKey: 'pi:a1', to: [], body: 'wake', replyTo: null, requestId: 'wake-1' });
    await sleep(Math.max(0, sent + PullWaitMs + SettleMs - performance.now()));
    const later = await participant(handle);
    assert.deepEqual([later.lastSeenAt, later.ackedSeq], [waiting, attached.cursor]);
    assert.deepEqual(events().filter(event => event.route === 'pull').map(event => event.status), [499]);
    // The control: a pull that does read changes what the roster shows.
    const pulled = await ok('v1/pull', 'bob', pull('b1', attached.cursor, 0));
    assert.deepEqual(pulled.messages.map(message => message.body), ['wake']);
    assert.notEqual((await participant(handle)).lastSeenAt, waiting);
  });
});
