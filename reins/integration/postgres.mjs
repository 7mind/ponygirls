// Exercise the packaged server as an unprivileged database owner, not the cluster superuser.
// This fixture intentionally accepts no database or application endpoint from its caller.
import assert from 'node:assert/strict';
import { pbkdf2Sync, randomBytes } from 'node:crypto';
import { mkdtemp, rm, stat, writeFile } from 'node:fs/promises';
import { request } from 'node:http';
import { tmpdir } from 'node:os';
import { isAbsolute, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { loopbackPort, withProcess, withServer } from './server.mjs';
import { accepts, account, decode, encode, network, writes } from './wire.mjs';
import { NetworkRequest_Connect, NetworkRequest_Disconnect, NetworkRequest_Status } from '../web/.cache/test/generated/typescript/reins/api/index.js';

const host = 'reins.example.invalid';
const origin = `https://${host}`;
const secret = () => randomBytes(32).toString('base64url');

async function privateFile(root, name, value) {
  const path = join(root, name);
  await writeFile(path, value, { mode: 0o600, flag: 'wx' });
  return path;
}

async function cluster(run) {
  const { ownedPostgres } = await import(join(process.env.PI_REINS_EXTENSIONS, 'ponygirls-inbox/tests/postgres-fixture.ts'));
  const fixture = await ownedPostgres();
  try {
    const { config } = fixture.create();
    await run({ jdbcUrl: `jdbc:postgresql://${config.host}:${config.port}/${config.database}`, databaseUser: config.user,
      databasePasswordFile: config.passwordFile });
  } finally { fixture.stop(); }
}

function api(port) {
  return (path, body, auth, expected) => new Promise((resolve, reject) => {
    const method = body === null ? 'GET' : 'POST';
    const structured = path.startsWith('/api/');
    const headers = { host, origin, ...(structured ? (method === 'GET' ? accepts : writes) : {}), 'x-account-request': '1',
      'sec-fetch-site': 'same-origin', 'x-forwarded-for': '127.0.0.1', ...auth };
    const req = request({ host: '127.0.0.1', port, path, headers, method, agent: false }, response => {
      const chunks = [];
      response.on('data', data => chunks.push(data)).on('error', reject).on('end', () => {
        if (response.statusCode !== expected) return reject(new Error(`${path}: expected HTTP ${expected}, got ${response.statusCode}`));
        const bytes = Buffer.concat(chunks);
        try {
          const value = !structured ? bytes.toString('utf8') : path === network && expected >= 400 ? null
            : decode(method, path, expected, response.headers['content-type'], bytes);
          resolve({ headers: response.headers, value });
        } catch (error) { reject(error); }
      });
    });
    req.on('error', reject).setTimeout(5000, () => req.destroy(new Error('HTTP deadline exceeded')));
    req.end(body === null ? undefined : encode(path, body));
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
      const modules = Array.from(page.value.matchAll(/<script [^>]*src="([^"]+)"/g), m => m[1]);
      assert.ok(modules.length > 0);
      for (const src of modules) assert.match((await call('/' + src, null, {}, 200)).headers['content-type'], /javascript/);
      const login = await call(account + '/login', { login: 'operator', password }, {}, 200);
      const cookie = login.headers['set-cookie'][0];
      assert.ok(cookie.startsWith('__Host-') && /;\s*Secure/i.test(cookie) && /;\s*HttpOnly/i.test(cookie) && /;\s*SameSite=Strict/i.test(cookie));
      const session = { cookie: cookie.split(';')[0], 'x-account-actor': login.value.user.actor };
      const issued = await call(account + '/tokens', { name: 'fixture', scopes: ['api'] }, session, 200);
      await call(network, new NetworkRequest_Status(), { ...session, origin: 'https://other.invalid' }, 403);
      const connect = await call(network, new NetworkRequest_Connect('tskey-auth-synthetic'), session, 200);
      assert.equal(connect.value.state, 'Connecting');
      return { session, tokenId: issued.value.token.id };
    });
    await serve(async () => {
      const profile = (await call(account, null, session, 200)).value;
      assert.ok(profile.tokens.some(t => t.id === tokenId));
      const change = async operation => (await call(network, operation, session, 200)).value;
      assert.equal((await change(new NetworkRequest_Status())).state, 'Online');
      assert.equal((await change(new NetworkRequest_Disconnect())).state, 'Off');
      // The gateway's dummy tailnet refuses this key; its words cross the control socket and the native server.
      await change(new NetworkRequest_Connect('tskey-auth-refused'));
      let refused;
      for (const deadline = Date.now() + 5000; ; await sleep(50)) {
        refused = await change(new NetworkRequest_Status());
        if (refused.state !== 'Connecting') break;
        assert.ok(Date.now() < deadline, 'the refused enrollment stayed connecting');
      }
      assert.deepEqual([refused.state, refused.failure, refused.url], ['Failed', 'Refused', '']);
      assert.ok(refused.detail.length > 0);
      assert.equal((await change(new NetworkRequest_Disconnect())).state, 'Off');
      await call(account + '/logout', {}, session, 200);
      await call(account, null, session, 401);
    });
  });
}

test('native PostgreSQL login, assets, enrollment, persisted session and token after restart, logout', { timeout: 120000 }, async () => {
  const root = await mkdtemp(join(tmpdir(), 'reins-pg-'));
  try { await cluster(db => verify(root, db)); }
  finally { await rm(root, { recursive: true, force: true }); }
});
