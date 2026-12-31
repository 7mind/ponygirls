// What the runs without a browser share (sso-smoke.mjs, sso-rollback.mjs): a service's executable started and stopped
// for a run, and the requests a browser makes of its account plane, with the cookies kept as a browser keeps them (a
// `SameSite=Strict` cookie is not sent with a navigation that another site started).
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { closeSync, openSync, rmSync } from 'node:fs';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import http from 'node:http';
import https from 'node:https';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';

export const ACCOUNT_ROOT = '/api/account/v1';
export const PROVIDER = 'people';
const FRAGMENT = '#account-sso=';
// Above the service's own deadline for a provider call (20 s), so that its answer is seen rather than ours.
const REQUEST_TIMEOUT_MS = 30_000;
const START_TIMEOUT_MS = 60_000;
const STOP_TIMEOUT_MS = 10_000;
const SIGNALS = ['SIGINT', 'SIGTERM', 'SIGHUP'];
export const POLL_MS = 100;
const SERVICE_LOG_LINES = 200;
// What the page sends with every account request (account-client.js ACCOUNT_REQUEST_HEADERS).
export const PAGE_HEADERS = { Accept: 'application/json', 'X-Account-Request': '1', 'X-Account-Scopes': 'all' };
export const PAGE_FETCH = { 'Sec-Fetch-Site': 'same-origin', 'Sec-Fetch-Mode': 'cors', 'Sec-Fetch-Dest': 'empty' };
const NAVIGATION_FROM_ELSEWHERE = { Accept: 'text/html', 'Sec-Fetch-Site': 'cross-site', 'Sec-Fetch-Mode': 'navigate', 'Sec-Fetch-Dest': 'document', 'Sec-Fetch-User': '?1' };

// The port is free when probed, not when the service binds it. It stays: the redirect address is registered with the
// issuer before the service starts, and a service that loses the port stops while starting, which fails the run aloud.
export async function freePort() {
  const listener = createServer();
  listener.listen(0, '127.0.0.1');
  await once(listener, 'listening');
  const { port } = listener.address();
  listener.close();
  await once(listener, 'close');
  return port;
}

// One request, never following a redirect: { status, headers, cookies: the Set-Cookie lines, body }. `anchors`: the
// PEM an https server is trusted by, or null for Node's own.
export async function exchange(url, { method, headers, body, anchors }) {
  const target = new URL(url);
  const options = { method, headers: { ...headers }, signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS), agent: false };
  if (body !== null) options.headers['Content-Length'] = Buffer.byteLength(body);
  const request = target.protocol === 'https:' ? https.request(target, anchors === null ? options : { ...options, ca: anchors }) : http.request(target, options);
  request.end(body ?? undefined);
  const [response] = await once(request, 'response');
  const chunks = [];
  for await (const chunk of response) chunks.push(chunk);
  return { status: response.statusCode, headers: response.headers, cookies: response.headers['set-cookie'] ?? [], body: Buffer.concat(chunks).toString('utf8') };
}

// The cookies of one browser for the service's origin.
export class Jar {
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

// `start` as the page sends it.
export const start = origin => exchange(`${origin}${ACCOUNT_ROOT}/sso/${PROVIDER}/start`, { method: 'POST', anchors: null,
  headers: { ...PAGE_HEADERS, ...PAGE_FETCH, Origin: origin, 'Content-Type': 'application/json' }, body: JSON.stringify({ returnTo: '/' }) });

// A sign-in as one fresh browser makes it. Answers { word, user, jar, seen: the issuer's requests during it }.
export async function signIn({ origin, issuer, anchors }) {
  const jar = new Jar();
  const from = issuer.requests.length;
  const started = await start(origin);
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

export async function read(origin, jar, pathname) {
  const answer = await exchange(`${origin}${ACCOUNT_ROOT}${pathname}`, { method: 'GET', headers: { ...PAGE_HEADERS, ...PAGE_FETCH, ...jar.header(false) }, body: null, anchors: null });
  assert.equal(answer.status, 200, `GET ${ACCOUNT_ROOT}${pathname} answered ${answer.status} ${answer.body}`);
  return JSON.parse(answer.body);
}

// The issuer as the `oidc` provider of a service's `accounts.sso` block.
export const provider = settings => ({ name: PROVIDER, kind: 'oidc', enabled: true, label: 'People', settings });

// Runs `work({ origin, logFile })` against the service started with `block`, and stops it on every way out. `logFile`
// is where the service's output goes. While it runs the process is in `children`, for the way out by a signal.
export async function withService({ service, executable, directory, name, port, block, children, say }, work) {
  const origin = `http://127.0.0.1:${port}`;
  const { args, env } = await service.launch({ directory, port, origin, block });
  const logFile = path.join(directory, `${name}.log`);
  const sink = openSync(logFile, 'w');
  const child = spawn(executable, args, { env, cwd: directory, stdio: ['ignore', sink, sink] });
  closeSync(sink);
  // An executable that cannot be started gives `error` and never `exit`.
  const exited = new Promise(resolve => { child.once('exit', resolve); child.once('error', resolve); });
  const stopped = () => child.pid === undefined || child.exitCode !== null || child.signalCode !== null;
  children.add(child);
  try {
    await once(child, 'spawn');
    const deadline = Date.now() + START_TIMEOUT_MS;
    for (;;) {
      assert.ok(!stopped(), `the service stopped while starting: ${child.exitCode ?? child.signalCode}`);
      assert.ok(Date.now() < deadline, `the service did not answer ${service.ready} within ${START_TIMEOUT_MS} ms`);
      const answer = await exchange(origin + service.ready, { method: 'GET', headers: { ...PAGE_HEADERS, ...PAGE_FETCH }, body: null, anchors: null }).catch(error => {
        if (error.code !== 'ECONNREFUSED') throw error;
        return null;
      });
      if (answer !== null) { assert.equal(answer.status, 200, `${service.ready} answered ${answer.status}`); break; }
      await pause(POLL_MS);
    }
    say(`${name}: the service answers at ${origin}`);
    const result = await work({ origin, logFile });
    assert.ok(!stopped(), `the service stopped during the run: ${child.exitCode ?? child.signalCode}`);
    return result;
  } catch (error) {
    const lines = (await readFile(logFile, 'utf8')).split('\n');
    say(`${name}: the service's output (the last ${SERVICE_LOG_LINES} lines):\n${lines.slice(-SERVICE_LOG_LINES).join('\n')}`);
    throw error;
  } finally {
    if (!stopped()) {
      child.kill('SIGTERM');
      const timer = setTimeout(() => child.kill('SIGKILL'), STOP_TIMEOUT_MS);
      await exited;
      clearTimeout(timer);
    }
    children.delete(child);
  }
}

// Runs `work({ directory, children })` in a directory of its own under the system's temporary one, named with
// `prefix`, for the run's keys, secrets and the services' output. The directory is removed on every way out. A signal
// ends the run as a failure does: the services in `children` stopped, the directory removed.
export async function inRunDirectory(prefix, say, work) {
  const children = new Set();
  let directory = null;
  for (const signal of SIGNALS) {
    process.once(signal, () => {
      for (const child of children) child.kill('SIGKILL');
      if (directory !== null) rmSync(directory, { recursive: true, force: true });
      say(`stopped by ${signal}`);
      process.exit(1);
    });
  }
  directory = await mkdtemp(path.join(tmpdir(), prefix));
  try {
    return await work({ directory, children });
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
}
