// Provider sign-in end to end through a service's real dashboard and real server, over the e2e issuer
// (sso-issuer.mjs), which is another site for the browser: `localhost` beside the service's `127.0.0.1`.
//
//   a. a person a rule admits clicks the provider's button and is in the signed-in view. The person returns by a
//      link on the issuer's page, so the return is a navigation that another site started: the callback carries the
//      flow cookie and no other, the session cookie set on its `303` is stored, the document that follows carries no
//      session cookie and is served, and the page's account read carries it. The case records these exchanges
//      (`observed` in the result);
//   b. a person a rule sends to review sees the waiting card, an administrator approves the application in Users, and
//      the person signs in;
//   c. a person no rule admits is back at the sign-in card with a refusal and no session;
//   d. a person whose attribute the issuer withdrew is refused although the account exists, and Users marks it.
//
// A harness calls `startFlowIssuer` before it starts its server, puts the returned `block` into the server's
// configuration as `accounts.sso`, and then `runSignInFlow`. The outcome of every sign-in is read from the wire (the
// word in the `Location` of the callback's `303`); the page is asked for its state (`data-view`, `data-row-id`), and
// by wording only where it has no other handle: the names of the controls that are clicked.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';
import { ISSUER_CONTINUE, startIssuer } from './sso-issuer.mjs';
import { UEBA_MEDIA_TYPE, decodeAccountResponse } from '../../account-ueba.js';

const ACCOUNT_ROOT = '/api/account/v1';
const PROVIDER = 'people';
const CLIENT_ID = 'e2e-flow';
const FRAGMENT = '#account-sso=';
const FLOW_COOKIE_SUFFIX = '-sso';
const UI_TIMEOUT_MS = 30_000;
const POLL_MS = 50;
// The account's own reads of the shared page: either answers `user.id`.
const ACCOUNT_READS = [ACCOUNT_ROOT, `${ACCOUNT_ROOT}/profile`];
const VIEWPORT = { width: 1440, height: 900 };
const PAGE_TEXT_LIMIT = 1500;
const FAILED_REQUEST_LIMIT = 12;
// The rules judge the claim `team`; a person's login is the username the service derives.
const STAFF = 'staff';
const GUESTS = 'guests';
const ADMITTED = { subject: 'subject-amber', login: 'amber', name: 'Amber Example', team: STAFF };
const REVIEWED = { subject: 'subject-bruno', login: 'bruno', name: 'Bruno Example', team: GUESTS };
const UNKNOWN = { subject: 'subject-carla', login: 'carla', name: 'Carla Example', team: null };

const claims = person => ({ preferred_username: person.login, name: person.name, email: `${person.login}@example.org`, ...(person.team === null ? {} : { team: person.team }) });

// The issuer for the flow, registered for the service at `serviceOrigin`, and the `accounts.sso` block that makes the
// service use it. Its files (also the client secret) are in `directory`, which the caller removes.
export async function startFlowIssuer({ directory, serviceOrigin }) {
  const secretFile = path.join(directory, 'sso-client-secret');
  const secret = randomBytes(24).toString('base64url');
  await writeFile(secretFile, secret, { mode: 0o600 });
  const redirect = `${serviceOrigin}${ACCOUNT_ROOT}/sso/${PROVIDER}/callback`;
  const issuer = await startIssuer({ directory, host: 'localhost', address: '127.0.0.1', clients: [{ id: CLIENT_ID, secret, authentication: 'basic', redirect }], authorization: 'page' });
  const block = {
    otherwise: 'deny',
    providers: [{ name: PROVIDER, kind: 'oidc', enabled: true, label: 'People',
      settings: { issuer: issuer.origin, clientId: CLIENT_ID, clientSecretFile: secretFile, caFile: issuer.anchors, asserted: { team: 'team' } } }],
    rules: [{ name: 'staff', provider: PROVIDER, asserted: { team: [STAFF] }, outcome: 'admit' },
      { name: 'guests', provider: PROVIDER, asserted: { team: [GUESTS] }, outcome: 'review' }],
  };
  return { issuer, block };
}

export async function runSignInFlow({ baseUrl, issuer, admin, browserType, launchOptions, evidenceDir }) {
  assert.ok(evidenceDir === null || path.isAbsolute(evidenceDir), 'evidenceDir is null or absolute');
  assert.notEqual(new URL(baseUrl).hostname, new URL(issuer.origin).hostname, 'the issuer is another site than the service');
  const started = Date.now();
  const pages = [];
  const observed = [];
  let current = 'setup';
  let shots = 0;
  for (const person of [ADMITTED, REVIEWED, UNKNOWN]) issuer.person(person.subject, claims(person));

  const browser = await browserType.launch(launchOptions);
  // One browser of one person. `exchanges` holds every answered request, in the order of the answers:
  // { method, url, kind, status, sent: the names of the cookies sent, set: the names of the cookies set, location, response }.
  async function device(name) {
    // The issuer's certificate is made for the run; no browser trusts it.
    const context = await browser.newContext({ viewport: VIEWPORT, ignoreHTTPSErrors: true });
    const page = await context.newPage();
    page.setDefaultTimeout(UI_TIMEOUT_MS);
    const record = { name, page, context, errors: [], failed: [], exchanges: [] };
    page.on('pageerror', error => record.errors.push(`${current}: ${error.message}`));
    page.on('dialog', native => { record.errors.push(`${current}: native ${native.type()} dialog`); void native.dismiss(); });
    page.on('response', response => {
      const request = response.request();
      if (response.status() >= 400) record.failed.push(`${current}: ${request.method()} ${new URL(response.url()).pathname} → ${response.status()}`);
      record.exchanges.push(Promise.all([request.allHeaders(), response.headersArray()]).then(([sent, got]) => ({
        method: request.method(), url: new URL(response.url()), kind: request.resourceType(), status: response.status(),
        sent: (sent.cookie ?? '').split('; ').filter(pair => pair !== '').map(pair => pair.slice(0, pair.indexOf('='))),
        set: got.filter(header => header.name.toLowerCase() === 'set-cookie').map(header => header.value.slice(0, header.value.indexOf('='))),
        location: got.find(header => header.name.toLowerCase() === 'location')?.value ?? null, response,
      })));
    });
    page.on('requestfailed', request => record.failed.push(`${current}: ${request.method()} ${new URL(request.url()).pathname} failed (${request.failure()?.errorText ?? 'unknown'})`));
    pages.push(record);
    return record;
  }
  async function shot(page, name) {
    if (evidenceDir === null) return;
    await mkdir(evidenceDir, { recursive: true });
    await page.screenshot({ path: path.join(evidenceDir, `${String(++shots).padStart(2, '0')}-${name}.png`), fullPage: true });
  }
  async function step(name, body) {
    current = name;
    try { await body(); } catch (error) {
      const report = [`provider sign-in flow failed at step ${name}: ${error instanceof Error ? error.message : String(error)}`];
      for (const record of pages) {
        let text = '(page closed)', url = '';
        if (!record.page.isClosed()) {
          url = record.page.url();
          text = await record.page.evaluate(() => document.body.innerText).catch(() => '(no text)');
        }
        report.push(`--- ${record.name} ${url}`, text.slice(0, PAGE_TEXT_LIMIT), ...record.errors.map(line => `page error: ${line}`),
          ...record.failed.slice(-FAILED_REQUEST_LIMIT).map(line => `request: ${line}`));
      }
      report.push(`--- the issuer's last requests`, ...issuer.requests.slice(-FAILED_REQUEST_LIMIT).map(request => `${request.method} ${request.path} → ${request.status}${request.refusal === null ? '' : ` (${request.refusal})`}`));
      throw new Error(report.join('\n'));
    }
  }

  const loginCard = page => page.locator('form[data-account-login]');
  const button = (scope, name) => scope.getByRole('button', { name, exact: true });
  const userButton = (page, login) => page.locator('button.user-button').filter({ hasText: login });
  const section = (page, view) => page.locator(`[data-account-outlet] section[data-view="${view}"]`);
  const userRow = (page, id) => section(page, 'users').locator(`tr[data-row-id="${id}"]`);
  async function openSignedOut(page) {
    await page.goto(`${baseUrl}/`);
    await loginCard(page).waitFor();
  }
  const sessionCookies = async record => (await record.context.cookies(baseUrl)).filter(cookie => !cookie.name.endsWith(FLOW_COOKIE_SUFFIX));

  // The person the issuer signs in clicks the provider's button on the sign-in card. Answers what the callback said:
  // { word, user, from, exchanges: this device's exchanges from the click on (from that index) }, once `arrived` (a locator) is there.
  async function signInWithProvider(record, person, arrived) {
    await openSignedOut(record.page);
    const from = record.exchanges.length;
    issuer.select(person.subject);
    await record.page.locator(`button[data-account-provider="${PROVIDER}"]`).click();
    // The issuer's page: the person goes on from there.
    await record.page.locator(ISSUER_CONTINUE).click();
    await arrived.waitFor();
    const exchanges = await Promise.all(record.exchanges.slice(from));
    const returned = exchanges.filter(exchange => exchange.url.origin === baseUrl && exchange.url.pathname === `${ACCOUNT_ROOT}/sso/${PROVIDER}/callback`);
    assert.equal(returned.length, 1, 'the browser was sent to the callback once');
    assert.equal(returned[0].status, 303);
    assert.ok(returned[0].location.startsWith(`/${FRAGMENT}`), `the callback sends the browser to ${returned[0].location}`);
    const fragment = new URLSearchParams(`word=${returned[0].location.slice(1 + FRAGMENT.length)}`);
    return { word: fragment.get('word'), user: fragment.get('user'), from, exchanges };
  }
  async function accountRead(response) {
    assert.equal(await response.headerValue('content-type'), UEBA_MEDIA_TYPE);
    return decodeAccountResponse('GET', new URL(response.url()).pathname, response.status(), await response.body());
  }
  // The administrator's Users list, read again: the page's view, and what the server answered the page for it.
  async function openUsers(record) {
    const answered = record.page.waitForResponse(response => new URL(response.url()).pathname === `${ACCOUNT_ROOT}/admin/users` && response.request().method() === 'GET');
    await record.page.goto(`${baseUrl}/`);
    await userButton(record.page, admin.login).click();
    await record.page.getByRole('menuitem', { name: 'Users', exact: true }).click();
    await section(record.page, 'users').waitFor();
    return (await accountRead(await answered)).users;
  }

  try {
    const operator = await device(admin.login);
    const amber = await device(ADMITTED.login);
    let amberAccount = null;

    await step('a. an admitted person is signed in; the session cookie of a cross-site return is stored and used', async () => {
      const { page } = amber;
      const result = await signInWithProvider(amber, ADMITTED, userButton(page, ADMITTED.login));
      assert.equal(result.word, 'ok');
      amberAccount = result.user;
      await shot(page, 'signed-in');

      // The signed-in view is there before the page has read the account: wait for that read.
      const isRead = (exchange, cookie) => exchange.url.origin === baseUrl && exchange.method === 'GET' && ACCOUNT_READS.includes(exchange.url.pathname) && exchange.sent.includes(cookie);
      const line = exchange => `${exchange.method} ${exchange.url.pathname} ${exchange.status}; cookies sent: ${exchange.sent.join(', ') || 'none'}; set: ${exchange.set.join(', ') || 'none'}`;
      const deadline = Date.now() + UI_TIMEOUT_MS;
      let own;
      for (;;) {
        own = (await Promise.all(amber.exchanges.slice(result.from))).filter(exchange => exchange.url.origin === baseUrl);
        const returned = own.find(exchange => exchange.url.pathname.endsWith('/callback'));
        const session = returned.set.filter(name => !name.endsWith(FLOW_COOKIE_SUFFIX));
        if (session.length !== 1 || own.some(exchange => isRead(exchange, session[0]))) break;
        assert.ok(Date.now() < deadline, `no account read of the page carried the session cookie within ${UI_TIMEOUT_MS} ms:\n${own.map(line).join('\n')}`);
        await pause(POLL_MS);
      }
      const at = own.findIndex(exchange => exchange.url.pathname.endsWith('/callback'));
      const callback = own[at];
      const session = callback.set.filter(name => !name.endsWith(FLOW_COOKIE_SUFFIX));
      assert.equal(session.length, 1, `the callback sets one session cookie, not ${callback.set.join(', ') || 'none'}`);
      const before = own.slice(0, at).find(exchange => exchange.method === 'POST' && exchange.url.pathname.endsWith('/start'));
      assert.ok(before.set.length === 1 && before.set[0].endsWith(FLOW_COOKIE_SUFFIX), 'start sets the flow cookie');
      assert.deepEqual(callback.sent, before.set, 'the provider\'s return carries the flow cookie and no other');
      const stored = (await sessionCookies(amber)).filter(cookie => cookie.name === session[0]);
      assert.equal(stored.length, 1, 'the browser stored the session cookie that the callback\'s 303 set');
      const documents = own.slice(at + 1).filter(exchange => exchange.kind === 'document');
      assert.ok(documents.length > 0 && documents[0].status === 200, 'the document that follows the redirect is served');
      assert.ok(!documents[0].sent.includes(session[0]), `the document of a return that another site started carries the session cookie (sent: ${documents[0].sent.join(', ')})`);
      const reads = own.slice(at + 1).filter(exchange => isRead(exchange, session[0]));
      assert.equal(reads[0].status, 200, 'the account read with the session cookie is answered');
      assert.equal((await accountRead(reads[0].response)).user.id, amberAccount, 'the account read answers the account of the sign-in');

      observed.push(`start: ${line(before)}`, `callback (Sec-Fetch-Site ${(await callback.response.request().allHeaders())['sec-fetch-site']}): ${line(callback)}`,
        `stored: ${stored[0].name}; SameSite=${stored[0].sameSite}; HttpOnly=${stored[0].httpOnly}; Secure=${stored[0].secure}`,
        `document after the redirect: ${line(documents[0])}`, `account read: ${line(reads[0])}`);
    });

    let brunoAccount = null;
    const bruno = await device(REVIEWED.login);
    await step('b. a person for review waits; an administrator approves in Users; the person signs in', async () => {
      const waiting = bruno.page.locator('[data-view="sso-pending"]');
      const first = await signInWithProvider(bruno, REVIEWED, waiting);
      assert.equal(first.word, 'pending');
      brunoAccount = first.user;
      assert.deepEqual(await sessionCookies(bruno), [], 'a sign-in that waits leaves no session');
      await shot(bruno.page, 'waiting');

      await openSignedOut(operator.page);
      const card = loginCard(operator.page);
      await card.getByLabel('Username', { exact: true }).fill(admin.login);
      await card.getByLabel('Password', { exact: true }).fill(admin.password);
      await button(card, 'Sign in').click();
      await userButton(operator.page, admin.login).waitFor();
      const listed = (await openUsers(operator)).find(user => user.id === brunoAccount);
      assert.equal(listed.standing, 'waiting', 'Users is told that the account waits');
      await shot(operator.page, 'users-waiting');
      await button(userRow(operator.page, brunoAccount), `Approve ${brunoAccount}…`).click();
      const application = operator.page.getByRole('dialog');
      await button(application, 'Approve').click();
      await application.waitFor({ state: 'detached' });

      const second = await signInWithProvider(bruno, REVIEWED, userButton(bruno.page, REVIEWED.login));
      assert.equal(second.word, 'ok');
      assert.equal(second.user, brunoAccount, 'the approved account is the one that waited');
    });

    await step('c. a person no rule admits is refused', async () => {
      const carla = await device(UNKNOWN.login);
      const result = await signInWithProvider(carla, UNKNOWN, loginCard(carla.page).locator('[role="alert"]:visible').first());
      assert.equal(result.word, 'refused');
      assert.deepEqual(await sessionCookies(carla), [], 'a refused sign-in leaves no session');
      await shot(carla.page, 'refused');
    });

    await step('d. a person whose attribute the issuer withdrew is refused, and Users marks the account', async () => {
      const before = (await openUsers(operator)).find(user => user.id === amberAccount);
      assert.equal(before.standing, 'admitted');
      assert.equal(await userRow(operator.page, amberAccount).locator('.chip-warn').count(), 0, 'no warning in the row of an admitted account');
      issuer.person(ADMITTED.subject, claims({ ...ADMITTED, team: null }));
      const elsewhere = await device(`${ADMITTED.login} (another browser)`);
      const result = await signInWithProvider(elsewhere, ADMITTED, loginCard(elsewhere.page).locator('[role="alert"]:visible').first());
      assert.equal(result.word, 'refused');
      assert.deepEqual(await sessionCookies(elsewhere), [], 'a refused sign-in leaves no session');
      const after = (await openUsers(operator)).find(user => user.id === amberAccount);
      assert.equal(after.standing, 'denied', 'Users is told that the account is no longer admitted');
      // The page's mark of that standing is a warning chip in the account's row.
      await userRow(operator.page, amberAccount).locator('.chip-warn').waitFor();
      await shot(operator.page, 'users-no-longer-admitted');
    });

    for (const record of pages) assert.deepEqual(record.errors, [], `page errors of ${record.name}`);
    return { durationMs: Date.now() - started, observed };
  } finally {
    await browser.close();
  }
}
