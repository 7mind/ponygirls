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
// Then one account for a person whose identity configuration assigns to a declared user (shared/service-auth/README.md,
// "The accounts that nobody can sign in to"), with the server started again in the middle:
//
//   e. a person who is a declared user signs in before configuration assigns the identity: the application's name had
//      to avoid the declared one, Users marks it, and the approval cannot be sent before the administrator has confirmed
//      that this is another person;
//   f. the person uses the second account; another declared user leaves an application, and an account that a rule
//      admits;
//   g. Users gives, for each of the three identities, the object that assigns it to its declared user. The
//      administrator disables the admitted account, and the deletion is offered for that row alone;
//   h. the harness stops the server and starts it again on the same store, with these objects in its configuration.
//      Before anyone has asked for the users, the session of the second account is ended, and the server has written
//      one line for each account that its start ended;
//   i. the administrator's pages still show the list of before the start: the approval of the application and the
//      enabling of the disabled account are refused, and each page reads the list again;
//   j. the accounts are superseded: neither approved nor enabled nor given a role, and the administrator deletes them;
//   k. the person signs in with the provider and is the declared user; every identity has one account.
//
// A harness calls `startFlowIssuer` before it starts its server, puts the returned `block` into the server's
// configuration as `accounts.sso`, and then `runSignInFlow`. Its configuration declares the administrator (`admin`:
// login and password) and a second user to whom an identity can be assigned (`colleague`: login). What the steps from
// h on need of the service it gives as `server`: `restart(assigned)` stops the server and starts it again on the same
// store, with each `identity` of `assigned` ([{ login, identity }]) an element of `identities` of the declared user
// with that login; `events()` answers the account events that the server has written to its output, each as the
// object of its fields.
//
// The outcome of every sign-in is read from the wire (the word in the `Location` of the callback's `303`), and so is
// what the server answered the page; the page is asked for its state (`data-view`, `data-row-id`, the marks and the
// controls of a row by `data-account-mark` and `data-account-action`), and by wording only where it has no other
// handle: the names of the controls that are clicked.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';
import { ISSUER_CONTINUE, startIssuer } from './sso-issuer.mjs';

const ACCOUNT_ROOT = '/api/account/v1';
const PROVIDER = 'people';
const CLIENT_ID = 'e2e-flow';
const FRAGMENT = '#account-sso=';
const FLOW_COOKIE_SUFFIX = '-sso';
const UI_TIMEOUT_MS = 30_000;
const POLL_MS = 50;
// The account's own reads of the shared page: either answers `user.id`.
const ACCOUNT_READS = [ACCOUNT_ROOT, `${ACCOUNT_ROOT}/profile`];
// What the page sends with every account request (account-client.js ACCOUNT_REQUEST_HEADERS).
const ACCOUNT_REQUEST_HEADERS = { Accept: 'application/json', 'X-Account-Request': '1', 'X-Account-Scopes': 'all' };
// The event of an account that the server ended by itself (shared/service-auth/README.md, "Events").
const SUPERSEDED = 'account.sso.superseded';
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

export async function runSignInFlow({ baseUrl, issuer, admin, colleague, server, browserType, launchOptions, evidenceDir }) {
  assert.ok(evidenceDir === null || path.isAbsolute(evidenceDir), 'evidenceDir is null or absolute');
  assert.notEqual(new URL(baseUrl).hostname, new URL(issuer.origin).hostname, 'the issuer is another site than the service');
  const started = Date.now();
  const pages = [];
  const observed = [];
  let current = 'setup';
  let shots = 0;
  // The two declared users as the issuer knows them: an identity has the login of its declared user, so the name that
  // the service derives for its account has to avoid the declared one. The colleague has two identities there.
  const persons = {
    dana: { subject: 'subject-dana', login: admin.login, name: 'Dana Example', team: GUESTS },
    egon: { subject: 'subject-egon', login: colleague.login, name: 'Egon Example', team: GUESTS },
    egonAtWork: { subject: 'subject-egon-at-work', login: colleague.login, name: 'Egon Example', team: STAFF },
  };
  for (const person of [ADMITTED, REVIEWED, UNKNOWN, ...Object.values(persons)]) issuer.person(person.subject, claims(person));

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
  // The account that the dashboard takes the person for: it names it on the outlet of the account page, which is hidden.
  const signedInAs = (page, id) => page.locator(`[data-account-outlet][data-account-user-id="${id}"]`).waitFor({ state: 'attached' });
  async function openSignedOut(page) {
    await page.goto(`${baseUrl}/`);
    await loginCard(page).waitFor();
  }
  const sessionCookies = async record => (await record.context.cookies(baseUrl)).filter(cookie => !cookie.name.endsWith(FLOW_COOKIE_SUFFIX));
  async function signInAsAdministrator(record) {
    await openSignedOut(record.page);
    const card = loginCard(record.page);
    await card.getByLabel('Username', { exact: true }).fill(admin.login);
    await card.getByLabel('Password', { exact: true }).fill(admin.password);
    await button(card, 'Sign in').click();
    await userButton(record.page, admin.login).waitFor();
  }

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
  // A row of Users says what the account is by its marks (`data-account-mark`) and what can be done by its controls
  // (`data-account-action`), which are buttons of the row or items of its menu.
  const rowMark = (page, id, mark) => userRow(page, id).locator(`[data-account-mark="${mark}"]`);
  const rowActions = (page, id) => userRow(page, id).locator('[data-account-action]').evaluateAll(nodes => nodes.map(node => node.dataset.accountAction));
  // The dialog that a control of a row opens.
  async function rowControl(page, id, action) {
    await userRow(page, id).waitFor();
    const control = userRow(page, id).locator(`[data-account-action="${action}"]`);
    if (!await control.isVisible()) await userRow(page, id).locator('button[aria-haspopup="menu"]').click();
    await control.click();
    const opened = page.locator('dialog[open]');
    await opened.waitFor();
    return opened;
  }
  const confirmButton = opened => opened.locator('button[type="submit"]');
  // The object that a dialog of Users gives for `identities` of a declared user.
  const declarationIn = async opened => JSON.parse(await opened.locator('[data-account-identity-fragment]').textContent());
  async function dismiss(page, opened) {
    await page.keyboard.press('Escape');
    await opened.waitFor({ state: 'detached' });
  }
  const userRoute = (id, action) => `${ACCOUNT_ROOT}/admin/users/${id}/${action}`;
  // What `send` makes the Users page post to `route`: the first such request with its answer, and the list that the
  // page reads when it has the answer.
  async function posted(record, route, send) {
    const to = (method, pathname) => response => response.request().method() === method && new URL(response.url()).pathname === pathname;
    const [answer, list] = await Promise.all([record.page.waitForResponse(to('POST', route)), record.page.waitForResponse(to('GET', `${ACCOUNT_ROOT}/admin/users`)), send()]);
    return { status: answer.status(), sent: answer.request().postDataJSON(), answer: await answer.json(), users: (await list.json()).users };
  }
  // The account read with the cookies of a person's browser, sent beside the page: its status, and the account that
  // it answers. A dashboard that has noticed by itself that its session ended has no such read left to make.
  async function accountRead(record) {
    const response = await record.context.request.get(`${baseUrl}${ACCOUNT_ROOT}`, { headers: ACCOUNT_REQUEST_HEADERS });
    return { status: response.status(), user: response.ok() ? (await response.json()).user.id : null };
  }
  // The administrator's Users list, read again: the page's view, and what the server answered the page for it.
  async function openUsers(record) {
    const answered = record.page.waitForResponse(response => new URL(response.url()).pathname === `${ACCOUNT_ROOT}/admin/users` && response.request().method() === 'GET');
    await record.page.goto(`${baseUrl}/`);
    await userButton(record.page, admin.login).click();
    await record.page.getByRole('menuitem', { name: 'Users', exact: true }).click();
    await section(record.page, 'users').waitFor();
    return (await (await answered).json()).users;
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
      assert.equal((await reads[0].response.json()).user.id, amberAccount, 'the account read answers the account of the sign-in');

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

      await signInAsAdministrator(operator);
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

    const dana = await device(`${persons.dana.name}, who is ${admin.login}`);
    const egon = await device(`${persons.egon.name}, who is ${colleague.login}`);
    const operatorElsewhere = await device(`${admin.login} (another browser)`);
    // The accounts that the sign-ins make, the declared users, and what configuration is to assign: [{ login, identity }].
    let duplicate = null, application = null, disabledAccount = null, adminId = null, colleagueId = null;
    const assigned = [];
    await step('e. a declared user applies before configuration assigns the identity: Users marks the name, and the approval waits for the confirmation that this is another person', async () => {
      const applied = await signInWithProvider(dana, persons.dana, dana.page.locator('[data-view="sso-pending"]'));
      assert.equal(applied.word, 'pending');
      duplicate = applied.user;

      const { page } = operator;
      const users = await openUsers(operator);
      const declared = login => users.find(user => user.source === 'declarative' && user.login === login).id;
      adminId = declared(admin.login);
      colleagueId = declared(colleague.login);
      assert.equal(users.find(user => user.id === duplicate).namesake, adminId, 'Users is told whose name the derived name had to avoid');
      await rowMark(page, duplicate, 'namesake').waitFor();
      await shot(page, 'users-namesake');
      const opened = await rowControl(page, duplicate, 'approve');
      const distinct = opened.locator('input[type="checkbox"]');
      assert.equal(await confirmButton(opened).isDisabled(), true, 'the approval cannot be sent before the confirmation');
      await shot(page, 'approval-of-a-namesake');
      const approval = await posted(operator, userRoute(duplicate, 'approve'), async () => {
        // Enter in the box sends nothing either.
        await distinct.press('Enter');
        await distinct.check();
        await confirmButton(opened).click();
      });
      assert.deepEqual([approval.status, approval.sent], [200, { distinctFrom: adminId }], 'the first approval on the wire is the confirmed one, and it names the declared user');
      await opened.waitFor({ state: 'detached' });
    });

    await step('f. the person uses the second account; another declared user leaves an application, and an account that a rule admits', async () => {
      const signedIn = await signInWithProvider(dana, persons.dana, userButton(dana.page, persons.dana.login));
      assert.deepEqual([signedIn.word, signedIn.user], ['ok', duplicate]);
      await signedInAs(dana.page, duplicate);
      assert.deepEqual(await accountRead(dana), { status: 200, user: duplicate });
      const applied = await signInWithProvider(egon, persons.egon, egon.page.locator('[data-view="sso-pending"]'));
      assert.equal(applied.word, 'pending');
      application = applied.user;
      const admitted = await signInWithProvider(egon, persons.egonAtWork, userButton(egon.page, persons.egon.login));
      assert.equal(admitted.word, 'ok');
      disabledAccount = admitted.user;
    });

    await step('g. Users gives what assigns each identity; the administrator disables the admitted account, and the deletion is offered for that row alone', async () => {
      const { page } = operator;
      await openUsers(operator);
      // An account in use that has the name of a declared user: "Link to … instead" gives the object and sends nothing.
      for (const [id, login] of [[duplicate, admin.login], [disabledAccount, colleague.login]]) {
        const link = await rowControl(page, id, 'link');
        assert.equal(await confirmButton(link).count(), 0, 'the dialog has nothing to send');
        assigned.push({ login, identity: await declarationIn(link) });
        await shot(page, 'link-instead');
        await dismiss(page, link);
      }
      // An application gives it in its approval, which is not given here.
      const waiting = await rowControl(page, application, 'approve');
      assigned.push({ login: colleague.login, identity: await declarationIn(waiting) });
      await dismiss(page, waiting);
      assert.deepEqual(assigned.map(entry => entry.identity.subject), [persons.dana, persons.egonAtWork, persons.egon].map(person => person.subject), 'each object names the identity of its account');

      const disabling = await rowControl(page, disabledAccount, 'disable');
      const disabled = await posted(operator, userRoute(disabledAccount, 'enabled'), () => confirmButton(disabling).click());
      assert.equal(disabled.status, 200);
      await disabling.waitFor({ state: 'detached' });
      await userRow(page, disabledAccount).locator('[data-account-action="enable"]').waitFor();
      // [what the list says, what the row offers] of the account in use, the application and the disabled account.
      const deletion = await Promise.all([duplicate, application, disabledAccount].map(async id =>
        [disabled.users.find(user => user.id === id).deletable === true, (await rowActions(page, id)).includes('delete')]));
      assert.deepEqual(deletion, [[false, false], [false, false], [true, true]], 'the list calls the disabled account alone deletable, and that row alone offers the deletion');
      await shot(page, 'users-before-the-assignment');
      // The administrator's other browser shows the same list, with the enabling. Both pages stay as they are until
      // step i.
      await signInAsAdministrator(operatorElsewhere);
      await openUsers(operatorElsewhere);
      await userRow(operatorElsewhere.page, disabledAccount).locator('[data-account-action="enable"]').waitFor();
    });

    await step('h. the server starts again with the identities assigned: its start ends the second account and the application, and writes a line for each', async () => {
      await server.restart(assigned);
      // Nobody has asked this server for the users: what follows is what its start did.
      assert.equal((await accountRead(dana)).status, 401, 'the session of the second account ended with the start');
      // Its page, loaded again, is the sign-in card.
      await openSignedOut(dana.page);
      const byTarget = (left, right) => left.target.localeCompare(right.target);
      const ended = (await server.events()).filter(event => event.event === SUPERSEDED).map(({ target, outcome, declared }) => ({ target, outcome, declared }));
      assert.deepEqual(ended.sort(byTarget), [{ target: duplicate, outcome: 'disabled', declared: adminId }, { target: application, outcome: 'deleted', declared: colleagueId }].sort(byTarget),
        'one line for each account that the start ended, with its declared user; the account that was disabled before is left as it was');
    });

    // The list that each of the administrator's pages reads after its refusal.
    const lists = new Map();
    await step('i. pages that show the list of before the start: the approval of the application and the enabling of the disabled account are refused, and the list is read again', async () => {
      const refused = async (record, id, action, route, refusal) => {
        const opened = await rowControl(record.page, id, action);
        const distinct = opened.locator('input[type="checkbox"]');
        const result = await posted(record, userRoute(id, route), async () => {
          if (await distinct.count() > 0) await distinct.check();
          await confirmButton(opened).click();
        });
        assert.deepEqual([result.status, result.answer.error.code], refusal, `the ${action} of ${id}`);
        await opened.locator('[role="alert"]:visible').waitFor();
        await shot(record.page, `${action}-refused`);
        await dismiss(record.page, opened);
        lists.set(record, result.users);
      };
      await refused(operator, application, 'approve', 'approve', [404, 'not-found']);
      assert.equal(lists.get(operator).some(user => user.id === application), false, 'the list has no such application');
      await userRow(operator.page, application).waitFor({ state: 'detached' });
      await refused(operatorElsewhere, disabledAccount, 'enable', 'enabled', [403, 'forbidden']);
    });

    await step('j. the accounts are superseded: neither approved nor enabled nor given a role; they hold nothing, and the administrator deletes them', async () => {
      for (const [record, id, by] of [[operator, duplicate, adminId], [operatorElsewhere, disabledAccount, colleagueId]]) {
        const { page } = record;
        const listed = lists.get(record).find(user => user.id === id);
        assert.deepEqual([listed.status, listed.superseded, listed.deletable], ['disabled', { by }, true], `Users is told that ${id} is superseded`);
        await rowMark(page, id, 'superseded').waitFor();
        const controls = await rowActions(page, id);
        assert.deepEqual(['approve', 'enable', 'admin', 'delete'].filter(action => controls.includes(action)), ['delete'], `the controls of ${id}`);
        await shot(page, 'users-superseded');
        const removal = await rowControl(page, id, 'delete');
        await shot(page, 'deletion');
        const deletion = await posted(record, userRoute(id, 'delete'), () => confirmButton(removal).click());
        assert.deepEqual([deletion.status, deletion.users.some(user => user.id === id)], [200, false], `the deletion of ${id}`);
        await removal.waitFor({ state: 'detached' });
        await userRow(page, id).waitFor({ state: 'detached' });
      }
    });

    await step('k. the person signs in with the provider and is the declared user; every identity has one account', async () => {
      const result = await signInWithProvider(dana, persons.dana, userButton(dana.page, persons.dana.login));
      assert.deepEqual([result.word, result.user], ['ok', adminId]);
      await signedInAs(dana.page, adminId);
      assert.deepEqual(await accountRead(dana), { status: 200, user: adminId });
      const users = await openUsers(operator);
      const accounts = person => users.filter(user => (user.identities ?? []).some(identity => identity.subject === person.subject)).map(user => user.id);
      assert.deepEqual([persons.dana, persons.egon, persons.egonAtWork].map(accounts), [[adminId], [colleagueId], [colleagueId]], 'each identity is listed under its declared user and under no other account');
    });

    for (const record of pages) assert.deepEqual(record.errors, [], `page errors of ${record.name}`);
    return { durationMs: Date.now() - started, observed };
  } finally {
    await browser.close();
  }
}
