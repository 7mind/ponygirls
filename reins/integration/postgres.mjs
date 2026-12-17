// Exercise the packaged server as an unprivileged database owner, not the cluster superuser.
// This fixture intentionally accepts no database or application endpoint from its caller.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { pbkdf2Sync, randomBytes } from 'node:crypto';
import { mkdtemp, rm, stat, writeFile } from 'node:fs/promises';
import { request } from 'node:http';
import { tmpdir } from 'node:os';
import { isAbsolute, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { loopbackPort, withProcess, withServer } from './server.mjs';

const host = 'reins.example.invalid';
const origin = `https://${host}`;
const account = '/api/account/v1';
const network = '/api/v1/network';
const secret = () => randomBytes(32).toString('base64url');

async function privateFile(root, name, value) {
  const path = join(root, name);
  await writeFile(path, value, { mode: 0o600, flag: 'wx' });
  return path;
}

async function cluster(root, run) {
  const bin = process.env.PG_BIN;
  if (!bin || !isAbsolute(bin)) throw new Error('PG_BIN must name the PostgreSQL tools');
  const data = join(root, 'pgdata');
  const port = await loopbackPort();
  const password = secret();
  const adminFile = await privateFile(root, 'admin', secret());
  const pg = (program, args, input) => execFileSync(join(bin, program), args, {
    cwd: root, env: { HOME: root, LC_ALL: 'C' }, timeout: 30000, input, stdio: ['pipe', 'ignore', 'inherit'],
  });
  pg('initdb', ['-D', data, '-U', 'fixture_admin', '--auth-local=trust', '--auth-host=scram-sha-256', '--no-sync',
    '--locale=C', '-E', 'UTF8', '--pwfile=' + adminFile]);
  pg('pg_ctl', ['-D', data, '-o', `-h 127.0.0.1 -p ${port} -k '${root}'`, '-l', join(root, 'pg.log'), '-w', 'start']);
  try {
    pg('psql', ['-X', '-v', 'ON_ERROR_STOP=1', '-U', 'fixture_admin', '-d', 'postgres', '-h', root, '-p', String(port)],
      `CREATE ROLE reins LOGIN PASSWORD '${password}';\nCREATE DATABASE reins OWNER reins;\n`);
    await run({ jdbcUrl: `jdbc:postgresql://127.0.0.1:${port}/reins`, databaseUser: 'reins',
      databasePasswordFile: await privateFile(root, 'db-password', password) });
  } finally { pg('pg_ctl', ['-D', data, '-w', '-m', 'fast', 'stop']); }
}

function api(port) {
  return (path, body, auth, expected) => new Promise((resolve, reject) => {
    const headers = { host, origin, 'content-type': 'application/json', 'x-account-request': '1',
      'sec-fetch-site': 'same-origin', 'x-forwarded-for': '127.0.0.1', ...auth };
    const req = request({ host: '127.0.0.1', port, path, headers, method: body === null ? 'GET' : 'POST', agent: false }, response => {
      let text = '';
      response.setEncoding('utf8').on('data', data => { text += data; }).on('error', reject).on('end', () => {
        if (response.statusCode !== expected) reject(new Error(`${path}: expected HTTP ${expected}, got ${response.statusCode}`));
        else resolve({ headers: response.headers, text });
      });
    });
    req.on('error', reject).setTimeout(5000, () => req.destroy(new Error('HTTP deadline exceeded')));
    req.end(body === null ? undefined : JSON.stringify(body));
  });
}

async function ready(checkRunning, probe, pendingCode) {
  const deadline = Date.now() + 30000;
  while (Date.now() < deadline) {
    checkRunning();
    try { return await probe(); }
    catch (e) { if (e.code !== pendingCode) throw e; }
    await sleep(100);
  }
  throw new Error('Service did not start');
}

async function verify(root, database) {
  const port = await loopbackPort();
  const socket = join(root, 'control.sock');
  const password = secret(), salt = randomBytes(16), iterations = 600000;
  const hash = pbkdf2Sync(password, salt, iterations, 32, 'sha256');
  const passwordHashFile = await privateFile(root, 'operator', `pbkdf2-sha256$${iterations}$${salt.toString('base64')}$${hash.toString('base64')}`);
  const config = await privateFile(root, 'server.conf', JSON.stringify({
    listen: { port }, gateway: { socket }, auth: { allowedOrigin: origin, ...database,
      users: [{ id: 'operator', userType: 'human', displayName: 'Test', tokens: [], enabled: true, admin: true, login: 'operator', passwordHashFile }],
      accounts: { enabled: true, keyFile: await privateFile(root, 'key', secret()), signup: { enabled: true, requireApproval: true } },
    },
  }));
  const call = api(port);
  const serve = run => withServer(root, config, false, async checkRunning => {
    await ready(checkRunning, () => call('/api/versions', null, {}, 200), 'ECONNREFUSED');
    return run();
  });
  const bin = process.env.REINS_NATIVE_BIN;
  if (!bin || !isAbsolute(bin)) throw new Error('REINS_NATIVE_BIN must name the directory of both native executables');
  await withProcess(join(bin, 'reins-tsnet'), ['--dummy', '--socket', socket, '--state-dir', join(root, 'nodes'),
    '--target', `http://127.0.0.1:${port}`, '--origin', origin], root, async checkRunning => {
    assert.ok((await ready(checkRunning, () => stat(socket), 'ENOENT')).isSocket());
    const { session, tokenId } = await serve(async () => {
      const page = await call('/', null, {}, 200);
      assert.match(page.headers['content-type'], /^text\/html/);
      const modules = Array.from(page.text.matchAll(/<script [^>]*src="([^"]+)"/g), m => m[1]);
      assert.ok(modules.length > 0);
      for (const src of modules) assert.match((await call('/' + src, null, {}, 200)).headers['content-type'], /javascript/);
      const login = await call(account + '/login', { login: 'operator', password }, {}, 200);
      const cookie = login.headers['set-cookie'][0];
      assert.ok(cookie.startsWith('__Host-') && /;\s*Secure/i.test(cookie) && /;\s*HttpOnly/i.test(cookie) && /;\s*SameSite=Strict/i.test(cookie));
      const session = { cookie: cookie.split(';')[0], 'x-account-actor': JSON.parse(login.text).user.actor };
      const issued = await call(account + '/tokens', { name: 'fixture', scopes: ['api'] }, session, 200);
      await call(network, { Status: {} }, { ...session, origin: 'https://other.invalid' }, 403);
      const connect = await call(network, { Connect: { authKey: 'tskey-auth-synthetic' } }, session, 200);
      assert.equal(JSON.parse(connect.text).state, 'Connecting');
      return { session, tokenId: JSON.parse(issued.text).token.id };
    });
    await serve(async () => {
      const profile = JSON.parse((await call(account, null, session, 200)).text);
      assert.ok(profile.tokens.some(t => t.id === tokenId));
      assert.equal(JSON.parse((await call(network, { Status: {} }, session, 200)).text).state, 'Online');
      assert.equal(JSON.parse((await call(network, { Disconnect: {} }, session, 200)).text).state, 'Off');
      await call(account + '/logout', {}, session, 200);
      await call(account, null, session, 401);
    });
  });
}

test('native PostgreSQL login, assets, enrollment, persisted session and token after restart, logout', { timeout: 120000 }, async () => {
  const root = await mkdtemp(join(tmpdir(), 'reins-pg-'));
  try { await cluster(root, db => verify(root, db)); }
  finally { await rm(root, { recursive: true, force: true }); }
});
