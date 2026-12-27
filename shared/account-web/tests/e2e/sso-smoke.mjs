// One provider sign-in without a browser against a service's executable, with its controls:
//
//   node sso-smoke.mjs <service> <absolute path of the executable>
//
// It starts the e2e issuer (sso-issuer.mjs) and the service, configured with the issuer as an `oidc` provider whose
// trust anchors come from the issuer's file, and makes the requests a browser makes: `start` from the page, the
// navigation to the issuer, the issuer's redirect to the callback, the page's account reads. The cookies are kept as
// a browser keeps them (a `SameSite=Strict` cookie is not sent with a navigation that another site started).
//
// What a pass says, and what fails otherwise:
//   1. A person the issuer signs in gets the outcome `ok` and a session, and the account reads with that session
//      answer the account of the fragment, with the login that only the ID token carried.
//   2. The service fetched discovery, the key set and the token from the issuer: the issuer answered each with 200,
//      and refused no request. The issuer speaks TLS only, with a certificate that no system store holds.
//   3. The same sign-in with a token signed by a key that is not in the key set (same key id) ends in `failed`
//      without a session, after the issuer answered the exchange with 200: the service verified the signature.
//   4. The service started without the anchors file answers `start` with 503 and no request reaches the issuer:
//      what let 1 to 3 through TLS was the file.
//
// How a service is started is in sso-smoke-<service>.mjs: `ready` (a path that answers 200 once it serves) and
// `launch({ directory, port, origin, block })`, which writes the configuration with `block` as `accounts.sso` and
// returns `{ args, env }`.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { closeSync, openSync } from 'node:fs';
import { mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import http from 'node:http';
import https from 'node:https';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';
import { startIssuer } from './sso-issuer.mjs';

const SERVICES = ['reins'];
const ACCOUNT_ROOT = '/api/account/v1';
const PROVIDER = 'people';
const CLIENT_ID = 'smoke';
const SUBJECT = 'person-1';
const LOGIN = 'rider';
const TEAM = 'riders';
const FRAGMENT = '#account-sso=';
// Above the service's own deadline for a provider call (20 s), so that its answer is seen rather than ours.
const REQUEST_TIMEOUT_MS = 30_000;
const START_TIMEOUT_MS = 60_000;
const STOP_TIMEOUT_MS = 10_000;
const POLL_MS = 100;
const SERVICE_LOG_LINES = 200;
// What the page sends with every account request (account-client.js ACCOUNT_REQUEST_HEADERS).
const PAGE_HEADERS = { Accept: 'application/json', 'X-Account-Request': '1', 'X-Account-Scopes': 'all' };
const PAGE_FETCH = { 'Sec-Fetch-Site': 'same-origin', 'Sec-Fetch-Mode': 'cors', 'Sec-Fetch-Dest': 'empty' };
const NAVIGATION_FROM_ELSEWHERE = { Accept: 'text/html', 'Sec-Fetch-Site': 'cross-site', 'Sec-Fetch-Mode': 'navigate', 'Sec-Fetch-Dest': 'document', 'Sec-Fetch-User': '?1' };

const say = text => console.log(`smoke: ${text}`);

async function freePort() {
  const listener = createServer();
  listener.listen(0, '127.0.0.1');
  await once(listener, 'listening');
  const { port } = listener.address();
  listener.close();
  await once(listener, 'close');
  return port;
}

// One request, never following a redirect: { status, headers, cookies: the Set-Cookie lines, body }.
async function exchange(url, { method, headers, body, anchors }) {
  const target = new URL(url);
  const options = { method, headers: { ...headers }, signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS), agent: false };
  if (body !== null) options.headers['Content-Length'] = Buffer.byteLength(body);
  const request = target.protocol === 'https:' ? https.request(target, { ...options, ca: anchors }) : http.request(target, options);
  request.end(body ?? undefined);
  const [response] = await once(request, 'response');
  const chunks = [];
  for await (const chunk of response) chunks.push(chunk);
  return { status: response.statusCode, headers: response.headers, cookies: response.headers['set-cookie'] ?? [], body: Buffer.concat(chunks).toString('utf8') };
}

// The cookies of one browser for the service's origin.
class Jar {
  #cookies = new Map();
  store(lines) {
    for (const line of lines) {
      const [pair, ...attributes] = line.split(';').map(part => part.trim());
      const name = pair.slice(0, pair.indexOf('='));
      const named = new Map(attributes.map(attribute => {
        const [key, ...value] = attribute.split('=');
        return [key.toLowerCase(), value.join('=')];
      }));
      if (named.get('max-age') !== undefined && Number(named.get('max-age')) <= 0) this.#cookies.delete(name);
      else this.#cookies.set(name, { pair, strict: (named.get('samesite') ?? '').toLowerCase() === 'strict' });
    }
  }
  // `crossSite`: the request is a navigation that another site started.
  header(crossSite) {
    const sent = [...this.#cookies.values()].filter(cookie => !(crossSite && cookie.strict)).map(cookie => cookie.pair);
    return sent.length === 0 ? {} : { Cookie: sent.join('; ') };
  }
  names() { return [...this.#cookies.keys()]; }
}

// A sign-in as one fresh browser makes it. Answers { word, user, jar, seen: the issuer's requests during it }.
async function signIn({ origin, issuer, anchors }) {
  const jar = new Jar();
  const from = issuer.requests.length;
  const started = await exchange(`${origin}${ACCOUNT_ROOT}/sso/${PROVIDER}/start`, { method: 'POST', anchors: null,
    headers: { ...PAGE_HEADERS, ...PAGE_FETCH, Origin: origin, 'Content-Type': 'application/json' }, body: JSON.stringify({ returnTo: '/' }) });
  assert.equal(started.status, 200, `start answered ${started.status} ${started.body}`);
  jar.store(started.cookies);
  const { location } = JSON.parse(started.body);
  assert.ok(location.startsWith(`${issuer.origin}/`), `start sends the browser to ${location}, not to the issuer`);

  const authorized = await exchange(location, { method: 'GET', headers: NAVIGATION_FROM_ELSEWHERE, body: null, anchors });
  assert.equal(authorized.status, 302, `the issuer refused the authorization request: ${issuer.requests.at(-1)?.refusal}`);
  const back = authorized.headers.location;
  assert.ok(back.startsWith(`${origin}${ACCOUNT_ROOT}/sso/${PROVIDER}/callback?`), `the issuer sends the browser to ${back}`);

  const returned = await exchange(back, { method: 'GET', headers: { ...NAVIGATION_FROM_ELSEWHERE, ...jar.header(true) }, body: null, anchors: null });
  assert.equal(returned.status, 303, `the callback answered ${returned.status} ${returned.body}`);
  jar.store(returned.cookies);
  const landing = returned.headers.location;
  assert.ok(landing.startsWith(`/${FRAGMENT}`), `the callback sends the browser to ${landing}`);
  const fragment = new URLSearchParams(`word=${landing.slice(1 + FRAGMENT.length)}`);
  return { word: fragment.get('word'), user: fragment.get('user'), jar, seen: issuer.requests.slice(from) };
}

async function read(origin, jar, pathname) {
  const answer = await exchange(`${origin}${ACCOUNT_ROOT}${pathname}`, { method: 'GET', headers: { ...PAGE_HEADERS, ...PAGE_FETCH, ...jar.header(false) }, body: null, anchors: null });
  assert.equal(answer.status, 200, `GET ${ACCOUNT_ROOT}${pathname} answered ${answer.status} ${answer.body}`);
  return JSON.parse(answer.body);
}

const served = (seen, method, pathname) => seen.filter(request => request.method === method && request.path === pathname && request.status === 200).length;
const refusals = seen => seen.filter(request => request.refusal !== null).map(request => `${request.method} ${request.path}: ${request.refusal}`);
const show = seen => seen.map(request => `${request.method} ${request.path} ${request.status}`).join(', ') || 'none';

// Runs `work({ origin })` against the service started with `block`, and stops it on every way out.
async function withService({ service, executable, directory, name, port, block }, work) {
  const origin = `http://127.0.0.1:${port}`;
  const { args, env } = await service.launch({ directory, port, origin, block });
  const logFile = path.join(directory, `${name}.log`);
  const sink = openSync(logFile, 'w');
  const child = spawn(executable, args, { env, cwd: directory, stdio: ['ignore', sink, sink] });
  closeSync(sink);
  const exited = once(child, 'exit');
  const stopped = () => child.exitCode !== null || child.signalCode !== null;
  try {
    await once(child, 'spawn');
    const deadline = Date.now() + START_TIMEOUT_MS;
    for (;;) {
      assert.ok(!stopped(), `the service stopped while starting: ${child.exitCode ?? child.signalCode}`);
      assert.ok(Date.now() < deadline, `the service did not answer ${service.ready} within ${START_TIMEOUT_MS} ms`);
      const answer = await exchange(origin + service.ready, { method: 'GET', headers: {}, body: null, anchors: null }).catch(error => {
        if (error.code !== 'ECONNREFUSED') throw error;
        return null;
      });
      if (answer !== null) { assert.equal(answer.status, 200, `${service.ready} answered ${answer.status}`); break; }
      await pause(POLL_MS);
    }
    say(`${name}: the service answers at ${origin}`);
    const result = await work({ origin });
    assert.ok(!stopped(), `the service stopped during the run: ${child.exitCode ?? child.signalCode}`);
    return result;
  } catch (error) {
    const lines = (await readFile(logFile, 'utf8')).split('\n');
    console.log(`smoke: ${name}: the service's output (the last ${SERVICE_LOG_LINES} lines):\n${lines.slice(-SERVICE_LOG_LINES).join('\n')}`);
    throw error;
  } finally {
    if (!stopped()) {
      child.kill('SIGTERM');
      const timer = setTimeout(() => child.kill('SIGKILL'), STOP_TIMEOUT_MS);
      await exited;
      clearTimeout(timer);
    }
  }
}

async function main() {
  const [serviceName, executablePath] = process.argv.slice(2);
  assert.ok(SERVICES.includes(serviceName) && executablePath !== undefined && path.isAbsolute(executablePath), `Usage: sso-smoke.mjs <${SERVICES.join('|')}> <absolute executable>`);
  const service = await import(`./sso-smoke-${serviceName}.mjs`);
  const executable = await realpath(executablePath);
  say(`${serviceName}: ${executable}`);

  const directory = await mkdtemp(path.join(tmpdir(), 'sso-smoke-'));
  let issuer = null;
  try {
    const secretFile = path.join(directory, 'client-secret');
    const secret = randomBytes(24).toString('base64url');
    await writeFile(secretFile, secret, { mode: 0o600 });
    const run = async (anchored, name, port, work) => {
      const settings = { issuer: issuer.origin, clientId: CLIENT_ID, clientSecretFile: secretFile, asserted: { team: 'team' } };
      if (anchored) settings.caFile = issuer.anchors;
      const block = { otherwise: 'deny', providers: [{ name: PROVIDER, kind: 'oidc', enabled: true, label: 'People', settings }],
        rules: [{ name: 'team', provider: PROVIDER, asserted: { team: [TEAM] }, outcome: 'admit' }] };
      return withService({ service, executable, directory, name, port, block }, work);
    };
    // The service's port is fixed first: the issuer registers the redirect address, as a provider does.
    const port = await freePort();
    const redirect = `http://127.0.0.1:${port}${ACCOUNT_ROOT}/sso/${PROVIDER}/callback`;
    issuer = await startIssuer({ directory, host: 'localhost', address: '127.0.0.1', clients: [{ id: CLIENT_ID, secret, authentication: 'basic', redirect }] });
    issuer.person(SUBJECT, { preferred_username: LOGIN, name: 'Rider One', email: 'rider@example.org', team: TEAM });
    say(`the issuer answers at ${issuer.origin}; its anchors are in a file made for this run`);
    const anchors = await readFile(issuer.anchors);

    await run(true, 'with-anchors', port, async ({ origin }) => {
      issuer.select(SUBJECT);
      const admitted = await signIn({ origin, issuer, anchors });
      say(`sign-in: outcome ${admitted.word}; the issuer saw: ${show(admitted.seen)}`);
      assert.deepEqual(refusals(admitted.seen), [], 'the issuer refused a request of the service');
      assert.equal(admitted.word, 'ok', 'the outcome of a sign-in that the issuer and the rule allow');
      for (const [method, pathname] of [['GET', '/.well-known/openid-configuration'], ['GET', '/keys'], ['POST', '/token']]) {
        assert.equal(served(admitted.seen, method, pathname), 1, `the issuer served ${method} ${pathname} once`);
      }
      const account = await read(origin, admitted.jar, '');
      const profile = await read(origin, admitted.jar, '/profile');
      const identities = (profile.identities ?? []).map(identity => `${identity.provider}:${identity.login}`);
      say(`account read: user ${account.user.id}; identities ${identities.join(', ') || 'none'}`);
      assert.equal(account.user.id, admitted.user, 'the account read answers the account of the fragment');
      assert.deepEqual(identities, [`${PROVIDER}:${LOGIN}`], 'the account has the identity that the ID token stated');

      issuer.signWith('unpublished');
      const forged = await signIn({ origin, issuer, anchors });
      issuer.signWith('published');
      say(`control, a token signed by a key outside the key set: outcome ${forged.word}; the issuer saw: ${show(forged.seen)}`);
      assert.deepEqual(refusals(forged.seen), [], 'the issuer refused a request of the service');
      assert.equal(served(forged.seen, 'POST', '/token'), 1, 'the issuer served the exchange of the control');
      assert.equal(forged.word, 'failed', 'the outcome of a sign-in whose token no published key signed');
      assert.deepEqual(forged.jar.names(), [], 'the control left no cookie');

      // The service still signs a person in: the control did not end in `failed` because the service broke.
      const again = await signIn({ origin, issuer, anchors });
      say(`sign-in after the control: outcome ${again.word}; the issuer saw: ${show(again.seen)}`);
      assert.equal(again.word, 'ok', 'the outcome of a sign-in after the control');
      assert.equal(again.user, admitted.user, 'the same person is the same account');
      assert.deepEqual(issuer.handshakeFailures, [], 'a client broke off a TLS handshake with the issuer');
    });

    await run(false, 'without-anchors', await freePort(), async ({ origin }) => {
      const from = issuer.requests.length;
      const started = await exchange(`${origin}${ACCOUNT_ROOT}/sso/${PROVIDER}/start`, { method: 'POST', anchors: null,
        headers: { ...PAGE_HEADERS, ...PAGE_FETCH, Origin: origin, 'Content-Type': 'application/json' }, body: JSON.stringify({ returnTo: '/' }) });
      const seen = issuer.requests.slice(from);
      say(`control, the service without the anchors file: start answered ${started.status}; the issuer saw: ${show(seen)}; handshakes broken off: ${issuer.handshakeFailures.length}`);
      assert.equal(started.status, 503, 'start of a service that cannot trust the issuer');
      assert.deepEqual(seen, [], 'no request reaches an issuer that the service does not trust');
      assert.ok(issuer.handshakeFailures.length > 0, 'the service reached the issuer and broke the handshake off');
    });
    say('passed');
  } finally {
    if (issuer !== null) await issuer.stop();
    await rm(directory, { recursive: true, force: true });
  }
}

await main();
