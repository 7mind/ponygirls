// The dashboard's Models view against a real Chronicle server: the selected executable in `serve` mode, an owned
// PostgreSQL database, the built dashboard, a declared embedding identity whose endpoint is a loopback stub of this
// script (one fixed vector for every text: it proves wiring, never a ranking), and one configured user. Nothing is
// ingested: the archive is empty, no annotation request is made, and the index's figures are of no session.
//
// Three checks, on one server:
//   1. the route /api/models/v1 answers a signed-in browser session and refuses every other caller;
//   2. the shared view's own scenario (shared/models-web/tests/e2e/view.mjs) in the section Models of Activity, with
//      the page's clock installed;
//   3. the view read again until it lists a recorded point with a call that its baseline reading did not list: the
//      one place where the executable's own loop, its plane and the page meet. The loop writes at the minute
//      boundaries of the real clock and a server has no clock to move, so this check waits in real time, once, under
//      one bound of its own (RECORDED_POINT_MS).
//
// Inputs (all required): CHRONICLE_SERVER (absolute executable), CHRONICLE_WEB_ROOT (built dashboard),
// PONYGIRLS_TEST_DATABASE_CHRONICLE (owned database descriptor of nix/tests/with-owned-postgres.py) with
// PONYGIRLS_OWNED_FIXTURE_ROOT (that wrapper's fixture root: the script opens no database that is not the wrapper's
// own, `ownedDatabase`), PLAYWRIGHT_BROWSERS_PATH (pinned Chromium).
// Run: with-service-postgres node chronicle/scripts/models-e2e.mjs (playwright-core from chronicle/web, npm ci).
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { pbkdf2Sync, randomBytes } from 'node:crypto';
import { access, appendFile, mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import { constants, readFileSync } from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { modelsViewFlow } from '../../shared/models-web/tests/e2e/view.mjs';
import { encodeAccountRequest, decodeAccountResponse, UEBA_MEDIA_TYPE } from '../../shared/account-web/account-ueba.js';
import { decodeModelsResponse } from '../../shared/models-web/models-ueba.js';

// What the fixture wrapper (nix/tests/with-owned-postgres.py) leaves of its ownership: the marker in its fixture root, and
// a database on a port of this host.
const OWNED_MARKER = '.owned-test-only', OWNED_MARKER_TEXT = 'ponygirls-owned-test-v1\n', OWNED_URL = 'jdbc:postgresql://127.0.0.1:';
const USER = 'operator';
const PBKDF2_ITERATIONS = 600_000;
const SALT_BYTES = 16;
const DERIVED_BYTES = 32;
const STARTUP_TIMEOUT_MS = 120_000;
const STOP_TIMEOUT_MS = 15_000;
const POLL_MS = 100;
// The annotation endpoint is never asked: nothing is ingested, so no job runs.
const UNUSED_MODEL_ENDPOINT = 'http://127.0.0.1:9/unused';
// The declared embedding identity. The card's title is the last part of the model's id.
const EMBEDDING_MODEL = 'chronicle-e2e/stub-embedding', EMBEDDING_TITLE = 'stub-embedding', EMBEDDING_REVISION = 'fixed-vector-v1';
const EMBEDDING_DIMENSIONS = 1024, QUERY_PREFIX = 'query: ', DOCUMENT_PREFIX = 'passage: ';
const ANNOTATION_MODEL = 'chronicle-e2e/unused-annotation', ANNOTATION_REVISION = 'unused', ANNOTATION_POLICY = 'strict-json-schema:responseTokens2048';
const MODELS_API = '/api/models/v1';
const RANGES = { '1h': 60, '24h': 288, '7d': 168, '30d': 180 };
// The session cookie of a server without `secureCookies` (Config.plainSessionCookieName).
const SESSION_COOKIE = 'chronicle_session';
const REQUEST_TIMEOUT_MS = 10_000;
const VIEWPORT = { width: 1440, height: 900 };
const UI_TIMEOUT_MS = 30_000;
const OUTLET = '[data-models-outlet]';

const MINUTE_MS = 60_000;
const READING_POLL_MS = 2000;
/** The last check's own search, by meaning (Search's default mode with a word): one text for the embedding endpoint,
 * through the server. It is made so that the loop has a call to write after the baseline reading. */
const OWN_SEARCH = 'harbour';
/** The server loop's own wait for its probe of the index, which precedes its write (`ModelReadingsWriter.ProbeDeadline`). */
const PROBE_DEADLINE_MS = 5000;
/** What the last check allows the loop beside its probe: to wake at the boundary and to write the minute. The server
 * gives no bound for it. */
const WRITE_ALLOWANCE_MS = 3000;
/** What the last check allows one reading of the page: the section left where it is open, opened by its tab, the hour
 * chosen, the rows of its data, the tile and the index line read (0.4 to 0.5 s in four runs of 2026-12-06 against the
 * server on the JVM, at loads of 41 to 55). No bound of the server's or of the page's. */
const READING_ALLOWANCE_MS = 2500;
/** What it allows its own search: the section left, the address set, the text embedded and the answer of the empty
 * archive shown (0.9 and 0.4 s in the two of those runs that printed it). */
const SEARCH_ALLOWANCE_MS = 5000;
/**
 * The one bound of the last check, in real time: it begins when the server is ready and the page is open and signed
 * in, and ends with the last assertion. A server has no clock to move, so the check waits for one minute boundary of
 * the server. `BUDGET` is what the check allows each part of that, term by term, and their sum is below the bound.
 * The terms are allowances, not a server's guarantees: only the minute and the loop's own deadline for its probe are
 * fixed; the loop's wake and write, a reading of the page and the search are the check's own figures, set above what
 * was measured (from the boundary to the end of the reading that listed the point: 1.7 and 2.2 s in those two runs,
 * where the terms allow 15 s). A part that takes longer than its allowance can make the check fail at the bound; the
 * failure's message gives what was measured:
 * each part's time against its allowance, the step under way at the bound among them, whether the loop's write had
 * shown, and the host's 1-minute load as a figure beside it. It is no product deadline, and nothing else waits for it.
 *
 * What the check observes inside it: a later reading of the view lists a recorded point with a call that the baseline
 * reading did not list (a minute that is not among the baseline's recorded points, or is there with fewer calls),
 * with a higher Calls figure and the index line of an archive without a session. A point that the baseline reading
 * lists with as many calls cannot satisfy it. What that is taken to show, on a host whose clock does not step back
 * between the two readings: the server's loop wrote a row of its readings after the server had read the store for
 * the baseline reading, at a real boundary of its clock, and the page showed it. What it does not establish: which
 * call the new point counts; whether the boundary came before or after the check's own search (a loop that wakes a
 * little late at a boundary takes a call made just after it into the minute before); that the write came after the
 * page had shown the baseline; and anything on a host whose clock steps back. The plane answers the rows up to the
 * minute in progress by the server's clock, so after a step back a later reading can list a row that was written
 * before the baseline reading, and the check can pass on it. The check's search is there so that there is a call to
 * write. That a query through the server is recorded as a call of its minute is the first case of `ModelsMountTest`
 * (chronicle/server/src/test/scala/chronicle/ModelsMountTest.scala), on a clock the case moves.
 */
const RECORDED_POINT_MS = 90_000;
/** The bound's arithmetic: what the check allows each part, in the order they follow one another. */
const BUDGET = {
  /** The baseline: one reading of the page, with the card of the model. */
  baseline: READING_ALLOWANCE_MS,
  /** The check's own search. */
  search: SEARCH_ALLOWANCE_MS,
  /** From the search's end to the next minute boundary, where the loop's pass takes what the recorder holds: at most a minute. */
  toBoundary: MINUTE_MS,
  /** The loop at the boundary: its probe of the index, then its wake and its write of the minute. */
  probe: PROBE_DEADLINE_MS,
  write: WRITE_ALLOWANCE_MS,
  /** Until a reading shows the point and the index line: the reading under way when the write lands (it may have asked
   * the summary before the write and the history after it), the pause, the next reading. */
  shown: READING_ALLOWANCE_MS + READING_POLL_MS + READING_ALLOWANCE_MS,
};
const BUDGET_MS = Object.values(BUDGET).reduce((sum, term) => sum + term, 0);
assert.ok(BUDGET_MS < RECORDED_POINT_MS, `the bound's terms (${BUDGET_MS} ms) are below the bound (${RECORDED_POINT_MS} ms)`);

const require = createRequire(new URL('../web/package.json', import.meta.url));
const { chromium } = require('playwright-core');

function required(name) {
  const value = process.env[name];
  if (value === undefined || value.length === 0) throw new Error(`${name} is required`);
  return value;
}
/**
 * The database of the wrapper's descriptor, or a refusal. The script starts a server in `serve` mode on that database
 * (its migrations, a declared embedding identity of the script's own, its workers), so it opens only a database that
 * the fixture wrapper made for it. Three conditions, as chronicle/cli/scripts/test-server.py asserts them of the same
 * descriptor, each before anything is written or started: the fixture root that the wrapper names carries the
 * wrapper's marker; the descriptor's password file is inside that root; the descriptor's URL is of a server on
 * 127.0.0.1. A refusal names its condition and no value of the descriptor.
 */
async function ownedDatabase() {
  const refuse = condition => { throw new Error(`the database is not the fixture wrapper's own: ${condition}; nothing was started`); };
  const root = await realpath(required('PONYGIRLS_OWNED_FIXTURE_ROOT')).catch(() => null);
  if (root === null || await readFile(path.join(root, OWNED_MARKER), 'utf8').catch(() => null) !== OWNED_MARKER_TEXT) refuse('the fixture root of PONYGIRLS_OWNED_FIXTURE_ROOT does not carry the marker of an owned test fixture');
  const descriptor = JSON.parse(required('PONYGIRLS_TEST_DATABASE_CHRONICLE'));
  const passwordFile = typeof descriptor.passwordFile === 'string' ? await realpath(descriptor.passwordFile).catch(() => null) : null;
  if (passwordFile === null || !`${passwordFile}${path.sep}`.startsWith(`${root}${path.sep}`)) refuse('the descriptor\'s password file is not inside the owned fixture root');
  if (typeof descriptor.jdbcUrl !== 'string' || !descriptor.jdbcUrl.startsWith(OWNED_URL)) refuse('the descriptor\'s URL is not of a server on 127.0.0.1');
  return descriptor;
}
async function freePort() {
  const server = http.createServer();
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve); });
  const { port } = server.address();
  await new Promise(resolve => server.close(resolve));
  return port;
}
function passwordHash(password) {
  const salt = randomBytes(SALT_BYTES);
  const key = pbkdf2Sync(password, salt, PBKDF2_ITERATIONS, DERIVED_BYTES, 'sha256');
  return `pbkdf2-sha256$${PBKDF2_ITERATIONS}$${salt.toString('base64')}$${key.toString('base64')}`;
}
async function secretFile(file, content) { await writeFile(file, `${content}\n`, { mode: 0o600 }); }

async function startServer(executable, webRoot, configFile, base, logFile) {
  const child = spawn(executable, ['serve', configFile], { stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, CHRONICLE_WEB_ROOT: webRoot } });
  let log = Promise.resolve();
  const record = chunk => { log = log.then(() => appendFile(logFile, chunk)); };
  child.stdout.on('data', record); child.stderr.on('data', record);
  const deadline = Date.now() + STARTUP_TIMEOUT_MS;
  while (Date.now() < deadline) {
    if (child.exitCode !== null || child.signalCode !== null) break;
    try { if ((await fetch(`${base}/api/versions`, { headers: { Accept: UEBA_MEDIA_TYPE }, signal: AbortSignal.timeout(1000) })).ok) return child; } catch {}
    await new Promise(resolve => setTimeout(resolve, POLL_MS));
  }
  await stopServer(child); await log;
  throw new Error(`Chronicle did not become ready:\n${(await readFile(logFile, 'utf8').catch(() => '')).slice(-4000)}`);
}
async function stopServer(child) {
  if (child === null || child.exitCode !== null || child.signalCode !== null) return;
  const exited = new Promise(resolve => child.once('exit', resolve));
  const kill = setTimeout(() => child.kill('SIGKILL'), STOP_TIMEOUT_MS);
  child.kill('SIGTERM'); await exited; clearTimeout(kill);
}

/**
 * The loopback embedding endpoint (OpenAI-style `{input: […]}` → `{data: [{index, embedding}], usage}`): the same unit
 * vector for every text, and as many prompt tokens as the texts have words. `requests` lists the inputs of every request.
 */
async function startEmbeddingStub() {
  const requests = [];
  const vector = Array.from({ length: EMBEDDING_DIMENSIONS }, (_, index) => (index === 0 ? 1 : 0));
  const server = http.createServer(async (request, response) => {
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    let input;
    try { ({ input } = JSON.parse(Buffer.concat(chunks).toString('utf8'))); } catch { input = null; }
    if (request.method !== 'POST' || !Array.isArray(input) || !input.every(text => typeof text === 'string')) { response.writeHead(400, { 'Content-Type': 'application/json' }).end('{}'); return; }
    requests.push(input);
    const tokens = input.reduce((sum, text) => sum + text.split(/\s+/).filter(word => word !== '').length, 0);
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({ data: input.map((_, index) => ({ index, embedding: vector })), usage: { prompt_tokens: tokens, total_tokens: tokens } }));
  });
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve); });
  return { url: `http://127.0.0.1:${server.address().port}/v1/embeddings`, requests, async close() { const closed = new Promise(resolve => server.close(resolve)); server.closeAllConnections(); await closed; } };
}

/**
 * One request with exactly the given headers (and the `Host` of the address): no cookie jar, and no header that a
 * browser or a client library adds. Only the MCP peer speaks JSON-RPC.
 */
function send(base, method, pathname, headers, body) {
  const mcp = pathname === '/mcp';
  const data = body === null ? null : mcp ? Buffer.from(JSON.stringify(body)) : encodeAccountRequest(method, pathname, body);
  const all = mcp ? { ...headers } : { ...headers, Accept: UEBA_MEDIA_TYPE };
  if (data !== null) Object.assign(all, { 'Content-Type': mcp ? 'application/json' : UEBA_MEDIA_TYPE, 'Content-Length': data.byteLength });
  return new Promise((resolve, reject) => {
    const sent = http.request(`${base}${pathname}`, { method, headers: all, agent: false, timeout: REQUEST_TIMEOUT_MS }, response => {
      const chunks = [];
      response.on('data', chunk => chunks.push(chunk));
      response.on('end', () => resolve({ status: response.statusCode, headers: response.headers, bytes: Buffer.concat(chunks) }));
      response.on('error', reject);
    });
    sent.on('timeout', () => sent.destroy(new Error(`${method} ${pathname}: no answer within ${REQUEST_TIMEOUT_MS} ms`)));
    sent.on('error', reject);
    sent.end(data);
  }).then(({ status, headers, bytes }) => {
    if (!mcp) assert.equal(headers['content-type'], UEBA_MEDIA_TYPE);
    const reply = mcp ? JSON.parse(bytes.toString('utf8')) : pathname.startsWith('/api/models/')
      ? decodeModelsResponse(pathname.split('?')[0], status, bytes) : decodeAccountResponse(method, pathname, status, bytes);
    return { status, headers, body: reply };
  });
}

const seconds = ms => (ms / 1000).toFixed(1);
const minuteOf = ms => Math.floor(ms / MINUTE_MS);
const loadAverage = () => readFileSync('/proc/loadavg', 'utf8').split(' ')[0];
/**
 * `run` under one outer bound: it ends with `run`'s own outcome, or at `ms` with a failure that `late` words. A `run`
 * that is given up goes on until the browser closes; what it ends with then is nobody's.
 */
async function bounded(ms, late, run) {
  let timer;
  const expired = new Promise((_, reject) => { timer = setTimeout(() => reject(new assert.AssertionError({ message: late() })), ms); });
  const running = run();
  running.catch(() => {});
  try { return await Promise.race([running, expired]); } finally { clearTimeout(timer); }
}

// The wrapper's ownership of the database first: until it holds, nothing is written, and neither stub nor server is started.
const database = await ownedDatabase();
const executable = required('CHRONICLE_SERVER');
const webRoot = required('CHRONICLE_WEB_ROOT');
required('PLAYWRIGHT_BROWSERS_PATH');
if (!path.isAbsolute(executable) || !path.isAbsolute(webRoot)) throw new Error('CHRONICLE_SERVER and CHRONICLE_WEB_ROOT must be absolute');
await access(executable, constants.X_OK);
await access(path.join(webRoot, 'index.html'));
for (const name of ['models.js', 'models-client.js', 'models.css']) await access(path.join(webRoot, name));

const dir = await mkdtemp(path.join(os.tmpdir(), 'chronicle-models-'));
let server = null, stub = null, browser = null, passed = 0;
const cleanup = async () => { if (browser !== null) await browser.close(); await stopServer(server); if (stub !== null) await stub.close(); await rm(dir, { recursive: true, force: true }); };
process.once('SIGTERM', () => { void cleanup().finally(() => process.exit(143)); });
/** One check: its name is printed with its outcome, and a failed one ends the run. */
async function check(name, run) {
  try { await run(); } catch (cause) { console.log(`not ok - ${name}`); throw cause; }
  passed++; console.log(`ok - ${name}`);
}
try {
  const password = randomBytes(24).toString('base64url');
  await secretFile(path.join(dir, 'user.password'), passwordHash(password));
  await secretFile(path.join(dir, 'model-credential'), 'unused');
  stub = await startEmbeddingStub();
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const configFile = path.join(dir, 'config.json');
  await writeFile(configFile, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, allowedOrigin: base, secureCookies: false,
    jdbcUrl: database.jdbcUrl, databaseUser: database.user, databasePasswordFile: database.passwordFile, databaseLimits: database.limits,
    users: [{ id: USER, login: USER, passwordHashFile: path.join(dir, 'user.password'), enabled: true, admin: true }],
    maxBodyBytes: 8388608, maxFiles: 16, maxFileBytes: 4194304, maxMessages: 10000, sessionTtlSeconds: 2592000,
    annotation: { requestPolicy: { identity: ANNOTATION_POLICY, responseTokens: 2048, body: {} }, endpoint: UNUSED_MODEL_ENDPOINT, model: ANNOTATION_MODEL, revision: ANNOTATION_REVISION, credentialFile: path.join(dir, 'model-credential'), timeoutSeconds: 60, maxResponseBytes: 65536 },
    embedding: { endpoint: stub.url, model: EMBEDDING_MODEL, revision: EMBEDDING_REVISION, credentialFile: path.join(dir, 'model-credential'), timeoutSeconds: 60, maxResponseBytes: 1048576, dimensions: EMBEDDING_DIMENSIONS, queryPrefix: QUERY_PREFIX, documentPrefix: DOCUMENT_PREFIX }
  }), { mode: 0o600 });
  server = await startServer(executable, webRoot, configFile, base, path.join(dir, 'server.log'));
  browser = await chromium.launch({ headless: true });

  /**
   * A signed-in page of the dashboard. `clock`: the page's clock is installed before the dashboard loads (the shared
   * scenario moves it). `asked` lists the resources of the view's API that the page asked, in order; `done` asserts
   * that nothing broke the page or its content security policy, and closes it.
   */
  async function open(clock) {
    const context = await browser.newContext({ viewport: VIEWPORT });
    await context.addInitScript(() => {
      window.modelsViolations = [];
      document.addEventListener('securitypolicyviolation', event => window.modelsViolations.push(`${event.effectiveDirective}: ${event.blockedURI}`));
    });
    const page = await context.newPage(), errors = [], asked = [];
    page.setDefaultTimeout(UI_TIMEOUT_MS);
    page.on('pageerror', error => errors.push(error.message));
    page.on('request', sent => {
      const { pathname } = new URL(sent.url());
      if (pathname === MODELS_API) asked.push('summary');
      else if (pathname.startsWith(`${MODELS_API}/`)) asked.push(pathname.slice(MODELS_API.length + 1));
    });
    if (clock) await page.clock.install();
    await page.goto(`${base}/`);
    await page.getByLabel('Username', { exact: true }).fill(USER);
    await page.getByLabel('Password', { exact: true }).fill(password);
    await page.getByRole('button', { name: 'Sign in', exact: true }).click();
    await page.getByRole('navigation', { name: 'Main navigation', exact: true }).waitFor();
    const done = async () => {
      assert.deepEqual(errors, [], 'no page errors');
      assert.deepEqual(await page.evaluate(() => window.modelsViolations), [], 'nothing of the page was refused by its content security policy');
      await context.close();
    };
    return { context, page, asked, done };
  }
  const outlet = page => page.locator(OUTLET);
  const navLink = (page, name) => page.getByRole('navigation', { name: 'Main navigation', exact: true }).getByRole('link', { name, exact: true });
  const tab = (page, name) => page.getByRole('main', { name: 'Activity', exact: true }).getByRole('navigation', { name: 'Activity sections', exact: true }).getByRole('link', { name: new RegExp(`^${name}( |$)`) });
  /** In the page: whether the section Models is left, which is its outlet gone. */
  const isLeft = selector => document.querySelector(selector) === null;
  /** Nothing in the view is styled inline. */
  const unstyled = async page => assert.deepEqual(await page.evaluate(selector => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0]);

  await check('the route /api/models/v1 on the real server: a signed-in browser session is answered the summary and the four histories, without a cookie set; no cookie and a forged cookie are 401; an issued token, without a cookie and beside one, is 403, and with a query 400; a path the plane does not have is its own 404', async () => {
    const { context, done } = await open(false);
    const [session] = (await context.cookies(base)).filter(cookie => cookie.name === SESSION_COOKIE);
    assert.ok(session !== undefined && session.httpOnly, 'the page signed in with an HttpOnly session cookie');
    const cookie = `${SESSION_COOKIE}=${session.value}`;
    const get = (pathname, headers) => send(base, 'GET', pathname, headers, null);
    const failureOf = answer => answer.body.code;
    const unset = answer => assert.deepEqual([answer.headers['set-cookie'], answer.headers['cache-control']], [undefined, 'no-store']);

    const answered = await get(MODELS_API, { Cookie: cookie });
    assert.equal(answered.status, 200); unset(answered);
    const summary = answered.body;
    assert.deepEqual([summary.version, summary.embedding.source, summary.embedding.identity, summary.embedding.manifest.model, summary.embedding.manifest.revision, summary.embedding.manifest.dimensions, summary.embedding.manifest.queryPrefix, summary.embedding.manifest.documentPrefix, summary.embedding.manifest.details],
      [1, 'declared', { state: 'declared' }, EMBEDDING_MODEL, EMBEDDING_REVISION, EMBEDDING_DIMENSIONS, QUERY_PREFIX, DOCUMENT_PREFIX, null]);
    assert.deepEqual([summary.embedding.adopted.id, summary.embedding.adopted.source, summary.embedding.earlier, summary.embedding.rebuilding], [summary.embedding.manifest.id, 'declared', [], undefined], 'the start adopted the declared manifest, the first of its ledger, and nothing is embedded again');
    assert.deepEqual(summary.annotation, { model: ANNOTATION_MODEL, revision: ANNOTATION_REVISION, policy: ANNOTATION_POLICY });
    for (const [range, points] of Object.entries(RANGES)) {
      const history = await get(`${MODELS_API}/history/${range}`, { Cookie: cookie });
      assert.equal(history.status, 200, range); unset(history);
      const read = history.body;
      assert.deepEqual([read.version, read.range, read.covered.length], [1, range, points]);
    }
    // Who is refused, each with the server's Failure and no cookie set.
    const token = await issueToken(base, cookie);
    const refusals = [
      ['no cookie', {}, MODELS_API, 401, 'unauthorized'],
      ['a forged session cookie', { Cookie: `${SESSION_COOKIE}=${randomBytes(32).toString('base64url')}` }, MODELS_API, 401, 'unauthorized'],
      ['an issued token without a cookie', { Authorization: `Bearer ${token}` }, MODELS_API, 403, 'forbidden'],
      ['an issued token beside the session cookie', { Authorization: `Bearer ${token}`, Cookie: cookie }, MODELS_API, 403, 'forbidden'],
      ['an issued token on a history', { Authorization: `Bearer ${token}` }, `${MODELS_API}/history/1h`, 403, 'forbidden'],
      // The account boundary asks for the query first.
      ['an issued token with a query', { Authorization: `Bearer ${token}` }, `${MODELS_API}?range=1h`, 400, 'invalid'],
      ['the session with a query', { Cookie: cookie }, `${MODELS_API}?range=1h`, 400, 'invalid'],
      // The plane's own 404 carries a Failure: the dashboard takes only a 404 without one for a server without the view.
      ['the session on a path the plane does not have', { Cookie: cookie }, `${MODELS_API}/history/2h`, 404, 'not-found'],
    ];
    for (const [who, headers, pathname, status, code] of refusals) {
      const refused = await get(pathname, headers);
      assert.deepEqual([refused.status, failureOf(refused)], [status, code], who); unset(refused);
    }
    // The token is a working credential where a token is one (the MCP endpoint): what the route refuses is a token as such.
    const ping = await send(base, 'POST', '/mcp', { Authorization: `Bearer ${token}`, Accept: 'application/json, text/event-stream' }, { jsonrpc: '2.0', id: 1, method: 'ping' });
    assert.deepEqual([ping.status, ping.body], [200, { jsonrpc: '2.0', id: 1, result: {} }]);
    await done();
  });

  await check('the shared view\'s scenario on the real server, in the section Models of Activity: opened by its tab, the declared model, a range, left, and nothing asked after it was left', async () => {
    const { page, asked, done } = await open(true);
    await modelsViewFlow({ page, mode: 'embedded', model: EMBEDDING_TITLE, requests: () => asked, account: null,
      open: async () => { await navLink(page, 'Activity').click(); await tab(page, 'Models').click(); },
      leave: () => tab(page, 'Overview').click() });
    await done();
  });

  // Last: it waits for a minute boundary of the real clock.
  await check(`the view read again on the real server until it lists a new recorded point: the card of the declared model; then, after the check's baseline reading of the view and one search by meaning of its own, a later reading lists in the hour's history a recorded point with a call that the baseline reading did not list, with a higher Calls figure, a Latency chart of the hour that is drawn and not empty, and the index line of an archive without a session, within one bound of ${RECORDED_POINT_MS / 1000} s from the page's opening (on a host whose clock does not step back between the readings this is taken as a row that the server's loop wrote after the server had read the store for the baseline; which call the point counts, whether its boundary came before or after the search, and that the write came after the page had shown the baseline are not established)`, async () => {
    const { page, done } = await open(false);
    // The bound begins here: the server is ready and the page is open.
    const empty = ['0 pieces embedded with this model', '0 waiting', '0 found by words only', 'of 0 pieces'];
    const indexed = reading => JSON.stringify(reading.index) === JSON.stringify(empty);
    /** What the check notes as it goes, for the failure at its bound: the step under way and when it began, the steps
     * that ended with what each took and when it ended, when the search ended, and what the page listed at the baseline
     * read and at the last reading that ended, with the points of that reading that the baseline read did not list. */
    const seen = { under: null, ended: [], searched: null, before: null, last: null, fresh: [] };
    /** One step of the check's own, with what it is allowed (null: no allowance of its own). */
    const step = async (name, allowed, work) => {
      const began = Date.now();
      seen.under = { name, allowed, began };
      const result = await work(), at = Date.now();
      seen.ended.push({ name, allowed, ms: at - began, at });
      seen.under = null;
      return result;
    };
    const exceeds = part => part.allowed !== null && part.ms > part.allowed;
    const measured = part => `${seconds(part.ms)} s${part.allowed === null ? '' : ` of ${seconds(part.allowed)} s allowed`}`;
    const listed = reading => (reading === null ? 'nothing read yet' : `Calls ${reading.calls}, the recorded points ${JSON.stringify([...reading.points])}, the index line ${JSON.stringify(reading.index)}`);
    /**
     * The check's failure at its bound, from what it had noted until then: what was measured, and no cause. It is in
     * one of five states, and the first sentence says which: the baseline read has not ended; no reading after the
     * search has ended; the last reading that ended lists no new point; it lists one beside another index line; it
     * lists one beside the expected index line, and what has not ended are the assertions after it.
     */
    const late = () => {
      const now = Date.now();
      const both = seen.last !== null && seen.fresh.length > 0 && indexed(seen.last);
      const missing = seen.before === null ? 'the baseline read has not ended'
        : seen.last === null ? 'no reading after the check\'s search has ended'
        : seen.fresh.length === 0 ? 'the last reading that ended lists no recorded point with a call that the baseline read did not list: the loop\'s write had not shown at that reading'
        : !both ? `the last reading that ended lists a recorded point with a call that the baseline read did not list (${seen.fresh.join(', ')}), and its index line is not ${JSON.stringify(empty)}: the loop's reading of the index had not shown at that reading`
        : `the last reading that ended lists a recorded point with a call that the baseline read did not list (${seen.fresh.join(', ')}) and the expected index line, and the assertions after that reading have not ended`;
      const readings = seen.ended.filter(part => part.name.startsWith('reading '));
      const ended = seen.ended.filter(part => part.allowed !== null && !readings.includes(part)).map(part => `${part.name} took ${measured(part)}`);
      if (readings.length > 0) ended.push(`${readings.length} readings after the search ended, the longest in ${measured(readings.reduce((longest, part) => (part.ms > longest.ms ? part : longest)))}`);
      const under = seen.under === null ? null : { ...seen.under, ms: now - seen.under.began };
      const overdue = [...seen.ended.filter(exceeds).map(part => part.name), ...(under !== null && exceeds(under) ? [`${under.name} (not ended)`] : [])];
      const boundary = seen.searched === null ? null : (minuteOf(seen.searched) + 1) * MINUTE_MS;
      // Said while something of the loop's has not shown: once a reading has the point and the index line it is beside the matter.
      const passedBoundary = boundary === null || both ? '' : now < boundary ? ' The first minute boundary after the search has not come.'
        : ` ${seconds(now - boundary)} s have passed since the first minute boundary after the search, where the terms allow the loop's probe and write and the readings ${seconds(BUDGET.probe + BUDGET.write + BUDGET.shown)} s.`;
      return `within ${RECORDED_POINT_MS / 1000} s of the page's opening ${missing} (the bound's terms come to ${BUDGET_MS / 1000} s). `
        + `Ended: ${ended.length === 0 ? 'no step' : ended.join('; ')}. `
        + `Under way at the bound: ${under === null ? 'no step' : `${under.name}, for ${measured(under)} so far, not ended`}. `
        + (overdue.length > 0 ? `Over its allowance: ${overdue.join(', ')}. A part of the check's own that is over its allowance says nothing of the view.` : 'No step of the check\'s own is over an allowance.')
        + passedBoundary
        + ` The host's 1-minute load is ${loadAverage()}. At the baseline read: ${listed(seen.before)}. At the last reading that ended: ${listed(seen.last)}`;
    };
    await bounded(RECORDED_POINT_MS, late, async () => {
      const range = outlet(page).getByRole('group', { name: 'Range', exact: true });
      const latency = outlet(page).locator('[data-chart="latency"]');
      const data = latency.locator('details.chart-data');
      const number = text => { assert.match(text, /^[0-9][0-9,]*$/, 'a count the page states exactly'); return Number(text.replaceAll(',', '')); };
      /** The section opened by its tab at the hour, read as it is: the recorded points of the hour, each the label of
       * its minute with the calls that ended in it, the tile of the calls, and the index line (none before the index
       * was read). */
      const read = async () => {
        await tab(page, 'Models').click();
        await outlet(page).getByRole('heading', { level: 1, name: 'Models', exact: true }).waitFor();
        await range.getByRole('button', { name: '1 h', exact: true }).click();
        await range.locator('button[aria-pressed="true"]').getByText('1 h', { exact: true }).waitFor();
        await outlet(page).locator('.models-tiles > .tile').first().waitFor();
        // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
        // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
        await latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: 'attached' });
        // The table is built when the disclosure has opened: a row for each of the hour's sixty points.
        if (!(await data.evaluate(details => details.open))) await data.locator('summary').click();
        await data.locator('tbody tr').first().waitFor();
        const points = new Map((await data.locator('tbody tr[data-recorded="true"]').evaluateAll(rows => rows.map(row => [row.cells[0].textContent, row.cells[1].textContent])))
          .map(([minute, calls]) => [minute, number(calls)]));
        const tile = await outlet(page).locator('.models-tiles > .tile').filter({ has: page.locator('.tile-label', { hasText: /^Calls$/ }) }).locator('.tile-value').innerText();
        const index = await outlet(page).locator('.models-index .index-figures > span').allInnerTexts();
        return { points, calls: tile === '–' ? 0 : number(tile), index };
      };
      // The reader reads again by leaving the section and opening it: both resources are asked at an opening.
      const leave = async () => { await tab(page, 'Overview').click(); await page.waitForFunction(isLeft, OUTLET); };

      // The baseline read: the view as it is. The card of the model does not wait for the loop.
      const before = await step('the baseline read', BUDGET.baseline, async () => {
        await navLink(page, 'Activity').click();
        const reading = await read();
        const card = outlet(page).locator('[data-role="embedding"]');
        await card.locator('.model-name').getByText(EMBEDDING_TITLE, { exact: true }).waitFor();
        assert.equal(await card.getAttribute('data-state'), 'in-use');
        assert.match(await card.innerText(), /Declared in configuration/);
        await unstyled(page);
        return reading;
      });
      seen.before = before;
      /** The recorded points with a call that a reading lists and the baseline reading did not: a minute that is not
       * among the baseline's recorded points, or is there with fewer calls. It compares two listings of the page and
       * nothing else: what that is taken to show, and on which host, stands beside RECORDED_POINT_MS. */
      const fresh = reading => [...reading.points].filter(([minute, calls]) => calls > (before.points.get(minute) ?? 0)).map(([minute]) => minute);

      // The check's own search, through the server. Its reason: it embeds one text, so the recorder holds a call after
      // the baseline read, and the loop has a point with a call to write at its next boundary. Which call the new
      // point counts, and which boundary wrote it, the check does not establish (RECORDED_POINT_MS).
      const embedded = stub.requests.length;
      await step('the check\'s own search', BUDGET.search, async () => {
        await leave();
        await page.evaluate(word => { window.location.hash = `#/search?${new URLSearchParams({ q: word })}`; }, OWN_SEARCH);
        // The archive is empty: the answer by meaning is that nothing matches.
        await page.getByRole('main', { name: 'Search', exact: true }).locator('section.empty[data-state="empty"]').waitFor();
      });
      seen.searched = Date.now();
      assert.deepEqual(stub.requests.slice(embedded), [[`${QUERY_PREFIX}${OWN_SEARCH}`]], 'the search asked the embedding endpoint for its one text, with the query\'s prefix');

      // The readings go on until one has both a point that the baseline read did not list and the index line. The
      // page asks the summary, which holds the index line, before the history: a write that lands between the two
      // gives the new point beside the earlier line, and the next reading has both.
      let after = null;
      for (let count = 1; after === null || seen.fresh.length === 0 || !indexed(after); count++) {
        if (after !== null) await step('the pause between two readings', null, () => new Promise(resolve => setTimeout(resolve, READING_POLL_MS)));
        const sectionOpen = after !== null;
        after = await step(`reading ${count} after the search`, READING_ALLOWANCE_MS, async () => { if (sectionOpen) await leave(); else await navLink(page, 'Activity').click(); return read(); });
        seen.last = after;
        seen.fresh = fresh(after);
      }
      // What that reading listed.
      await step('the last assertions', null, async () => {
        assert.ok(after.calls > before.calls, `the tile of the calls counts ${after.calls} after ${before.calls} at the baseline read`);
        // Drawn, the plot holds a series: a point alone is a marker, which has no box to be seen by.
        assert.equal(await latency.locator('svg.chart .chart-empty').count(), 0);
        assert.ok(await latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count() > 0, 'the Latency chart draws a point or a line');
        await unstyled(page);
        await done();
      });
    });
    // What the check measured of its own parts, for whoever reads the run: the allowances above are set against these.
    const readings = seen.ended.filter(part => part.name.startsWith('reading '));
    const boundary = (minuteOf(seen.searched) + 1) * MINUTE_MS, shown = readings.at(-1).at;
    console.log(`# measured: ${seen.ended.filter(part => part.allowed !== null && !readings.includes(part)).map(part => `${part.name} ${seconds(part.ms)} s`).join(', ')}; ${readings.length} readings after the search, the longest ${seconds(Math.max(...readings.map(part => part.ms)))} s; `
      + `the search ended ${seconds(boundary - seen.searched)} s before a minute boundary, and the reading that listed the new point ended ${seconds(shown - boundary)} s after that boundary; the host's 1-minute load ${loadAverage()}`);
  });
  console.log(`# ${passed} checks passed against the real Chronicle server`);
  await stopServer(server);
  // What the server said in this run, from its start to its stop: its own lines, for whoever reads the run.
  for (const line of (await readFile(path.join(dir, 'server.log'), 'utf8')).split('\n')) if (line !== '') console.log(`# server: ${line}`);
} catch (error) {
  console.error(error instanceof Error ? error.stack ?? error.message : error);
  const log = await readFile(path.join(dir, 'server.log'), 'utf8').catch(() => '');
  console.error(`# the server's log, its last lines:\n${log.slice(-4000)}`);
  process.exitCode = 1;
} finally {
  await cleanup();
}

/** A token issued to the signed-in user through the account API, as the dashboard's account page issues one. */
async function issueToken(base, cookie) {
  const account = await send(base, 'GET', '/api/account/v1', { Cookie: cookie }, null);
  assert.equal(account.status, 200, 'the account of the session');
  const issued = await send(base, 'POST', '/api/account/v1/tokens', { Cookie: cookie, Origin: base, 'X-Account-Actor': account.body.user.actor }, { name: 'models-e2e', scopes: ['Read'] });
  assert.equal(issued.status, 200, 'a token is issued');
  const { secret } = issued.body;
  assert.ok(typeof secret === 'string' && secret.length > 0);
  return secret;
}
