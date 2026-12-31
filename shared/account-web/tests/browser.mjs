// Lean behavioural checks of the shared account views on the controlled-route harness (dev/index.html):
// real Chromium, DOM, focus and clipboard; the account HTTP plane is the in-page fake of dev/fake-server.js.
// Run: nix develop .#chronicle --command node shared/account-web/tests/browser.mjs
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createRequire } from 'node:module';
import { isDeepStrictEqual } from 'node:util';
import { startDevServer } from '../dev/serve.mjs';
import { FAKE_LOCKED_CODE, FAKE_LOCKED_LOGIN, FAKE_PASSWORD, FAKE_PROVIDER_LOCATION, FAKE_PROVIDERS, FAKE_TOKEN_SECRET, FAKE_WRONG_CODE } from '../dev/fake-server.js';
import { LONG_TOKEN_NAME, longLogin } from '../dev/scenarios.js';
import { LAYOUT_SCALES, launchWithScrollbars, layoutContext, resizeWindow, assertQuiescentAroundThreshold } from '../../ui-web/tests/layout-quiescence.mjs';

const require = createRequire(new URL('../../../chronicle/web/package.json', import.meta.url));
const { chromium } = require('playwright-core');
if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Use the pinned Chromium environment (nix develop .#chronicle); no browser downloads.');

const STEP_TIMEOUT_MS = 5000;
const MASTHEAD_PX = 48, VIEWBAR_PX = 56;
const HOLD_PREFIX = 'A request on this page is still running';
const server = await startDevServer({ port: 0 });
const browser = await chromium.launch({ headless: true });
let cases = 0;

// Every case gets a fresh context; `calls` survives reloads through an exposed binding.
async function run(name, body) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, permissions: ['clipboard-read', 'clipboard-write'] });
  const page = await context.newPage(), calls = [], errors = [];
  page.setDefaultTimeout(STEP_TIMEOUT_MS);
  page.on('pageerror', error => errors.push(error.message));
  page.on('dialog', native => { errors.push(`native ${native.type()} dialog: ${native.message()}`); void native.dismiss(); });
  await page.exposeFunction('__accountCall', call => { calls.push(call); });
  const open = async (scenario, extra = '') => {
    await page.goto(`${server.origin}/?scenario=${scenario}&steps=0${extra}`);
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
  };
  try { await body({ page, calls, open, errors }); assert.deepEqual(errors, []); cases++; console.log(`PASS account views: ${name}`); }
  finally { await context.close(); }
}
const storageText = page => page.evaluate(() => JSON.stringify([{ ...localStorage }, { ...sessionStorage }, document.cookie]));
const callsTo = (calls, path) => calls.filter(call => call.path === path);
const posts = (calls, path) => callsTo(calls, path).filter(call => call.method === 'POST').length;
const dialog = (page, name) => page.getByRole('dialog', { name, exact: true });
const button = (page, name) => page.getByRole('button', { name, exact: true });
const loginCard = page => page.locator('form[data-account-login]');
// Fills the module's sign-in card and submits it; returns once the card is no longer busy (an attempt refused in the page
// never makes it busy).
async function submitCard(page, password, totp) {
  const card = loginCard(page);
  await card.getByLabel('Password', { exact: true }).fill(password);
  if (totp !== null) await card.locator('input[name="totp"]').fill(totp);
  await button(page, 'Sign in').click();
  await page.locator('form[data-account-login]:not([aria-busy="true"])').waitFor({ state: 'attached' });
}
// [title or null, body text] of the one notice inside `scope`.
const noticeText = scope => scope.locator('.notice').evaluate(notice => {
  const grow = notice.querySelector('.grow'), title = grow.querySelector('.notice-title');
  return [title === null ? null : title.textContent, [...grow.childNodes].filter(node => node !== title).map(node => node.textContent).join('')];
});
// Proof-carrying request bodies are compared in memory; a mismatch reports the request index and member names only.
const bodyMismatches = (calls, expected) => calls.length !== expected.length ? [`${calls.length} requests, ${expected.length} expected`]
  : calls.flatMap((call, index) => isDeepStrictEqual(call.body, expected[index]) ? [] : [`request ${index}: members ${Object.keys(call.body).sort().join(',')}`]);
// The accessible description Chromium computes for the element `selector` matches.
async function accessibleDescription(page, selector) {
  const cdp = await page.context().newCDPSession(page);
  try {
    const { root } = await cdp.send('DOM.getDocument', { depth: 0 });
    const { nodeId } = await cdp.send('DOM.querySelector', { nodeId: root.nodeId, selector });
    const { nodes } = await cdp.send('Accessibility.getPartialAXTree', { nodeId, fetchRelatives: false });
    return nodes[0].description === undefined ? null : nodes[0].description.value;
  } finally { await cdp.detach(); }
}
const LOGIN_REJECTED = 'Invalid username or password. Check both and try again.';
const LOGIN_CODE_FORMAT = 'Enter the 6-digit code.';
const WRONG_SIX_DIGITS = '135792';
const LOGIN_REJECTED_WITH_CODE = 'Invalid username, password or authenticator code. Check them and try again.';
const LOGIN_CODE_HINT = 'Sure the password is right? After repeated failed attempts, sign-in with the password alone pauses for up to 15 minutes. Add the current code from your authenticator app to sign in right away.';
// The fake answers 429 with Retry-After 840 s.
const SIGN_IN_PAUSED = 'Sign-in is paused. Try again in 14 minutes.';
const RECOVERY_REJECTED = 'Recovery was not accepted. Check the username and enter the code your authenticator shows right now. For accounts managed in server configuration, ask an administrator. After repeated failed attempts, recovery pauses for 15 minutes or longer.';
const RECOVERY_PAUSED = 'Recovery is paused. Try again in 14 minutes.';
async function mint(page, name) {
  await button(page, 'New token').click();
  await page.getByLabel('Name', { exact: true }).fill(name);
  await button(page, 'Create token').click();
}

try {
  await run('login asks for the second factor and keeps the credentials in memory only', async ({ page, calls, open }) => {
    await open('login-totp');
    await page.getByLabel('Username', { exact: true }).fill('alice');
    await page.getByLabel('Password', { exact: true }).fill(FAKE_PASSWORD);
    await button(page, 'Sign in').click();
    await page.getByText('Signing in as').waitFor();
    assert.equal(await page.locator('form[data-account-login]').isHidden(), true);
    assert.equal(await page.locator('form[data-account-login] input[name="password"]').inputValue(), '', 'the password field is cleared on submit');
    await page.getByLabel('6-digit code', { exact: true }).fill(FAKE_WRONG_CODE);
    await button(page, 'Verify and sign in').click();
    await page.getByText('That code did not match').waitFor();
    await page.getByLabel('6-digit code', { exact: true }).fill('123456');
    const reloaded = page.waitForEvent('load');
    await button(page, 'Verify and sign in').click();
    await reloaded;
    assert.deepEqual(callsTo(calls, '/login').map(call => call.body), [
      { login: 'alice', password: FAKE_PASSWORD }, { login: 'alice', password: FAKE_PASSWORD, totp: FAKE_WRONG_CODE }, { login: 'alice', password: FAKE_PASSWORD, totp: '123456' }]);
    assert.equal((await storageText(page)).includes(FAKE_PASSWORD), false);
  });

  await run('login: after the first refusal the card offers the optional authenticator code, checks it in the page, clears it on submit, and a code opens a locked account', async ({ page, calls, open }) => {
    await open('login-locked');
    const card = loginCard(page), code = card.locator('input[name="totp"]'), password = card.getByLabel('Password', { exact: true });
    await card.getByRole('link', { name: 'Forgot password?', exact: true }).waitFor();
    assert.equal(await code.count(), 0, 'the first view has no code field');
    await card.getByLabel('Username', { exact: true }).fill(FAKE_LOCKED_LOGIN);
    await submitCard(page, FAKE_PASSWORD, null);
    await code.waitFor();
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED], 'the password alone is refused while the lock holds');
    assert.equal(await page.evaluate(() => document.activeElement.name), 'password', 'the focus goes to the password, as before');
    assert.deepEqual(await code.evaluate(input => {
      const field = input.closest('.field'), label = input.labels.length === 1 ? input.labels[0] : null;
      return { label: label === null ? null : [...label.childNodes].map(node => node.nodeType === Node.TEXT_NODE ? node.textContent : `<${node.className}>${node.textContent}`),
        hint: field.querySelector('.hint').textContent, after: field.previousElementSibling.contains(input.form.elements.namedItem('password')), before: field.nextElementSibling.textContent,
        input: [input.type, input.inputMode, input.autocomplete, input.maxLength, input.required] };
    }), { label: ['Authenticator code ', '<muted xs>optional'], hint: LOGIN_CODE_HINT, after: true, before: 'Sign in', input: ['text', 'numeric', 'one-time-code', 6, false] });
    assert.equal(await card.getByRole('textbox', { name: 'Authenticator code optional', exact: true }).count(), 1, 'the field is named by its label');
    assert.equal(await accessibleDescription(page, 'form[data-account-login] input[name="totp"]'), LOGIN_CODE_HINT, 'the hint is the field\'s description');

    await submitCard(page, 'not the password', '      ');
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED], 'a field of spaces carries no code');
    for (const [label, malformed] of [['five digits', '12345'], ['letters', 'abcdef'], ['an inner space', '12 456']]) {
      await submitCard(page, 'not the password', malformed);
      assert.equal(await code.getAttribute('aria-invalid'), 'true', label);
      assert.equal(await card.locator('.field-error:not([hidden])').textContent(), LOGIN_CODE_FORMAT, label);
      assert.equal(await accessibleDescription(page, 'form[data-account-login] input[name="totp"]'), `${LOGIN_CODE_HINT} ${LOGIN_CODE_FORMAT}`, `${label}: hint and error describe the field`);
      assert.deepEqual([await code.inputValue() === malformed, await password.inputValue() === 'not the password'], [true, true], `${label}: the code and the password stay as typed`);
      assert.equal(await page.evaluate(() => document.activeElement.name), 'totp', `${label}: the focus goes to the code`);
    }
    assert.equal(callsTo(calls, '/login').length, 2, 'a malformed code sends nothing');
    await submitCard(page, 'not the password', '123456');
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED_WITH_CODE]);
    assert.deepEqual([await code.inputValue() === '', await password.inputValue() === '', await code.getAttribute('aria-invalid')], [true, true, null], 'code and password are empty after a request was sent');
    assert.equal(await accessibleDescription(page, 'form[data-account-login] input[name="totp"]'), LOGIN_CODE_HINT, 'the error is gone from the description');
    const codeError = page.locator(`[id="${await code.getAttribute('id')}-error"]`);
    assert.deepEqual([await codeError.getAttribute('role'), await codeError.isHidden()], ['alert', true], 'the field\'s error is an alert, hidden while empty');
    await code.fill('123');
    await code.press('Enter');
    assert.equal(await codeError.textContent(), LOGIN_CODE_FORMAT, 'Enter in the code field with a short value announces the error');
    assert.equal(callsTo(calls, '/login').length, 3, 'and sends nothing');
    await submitCard(page, FAKE_PASSWORD, WRONG_SIX_DIGITS);
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED_WITH_CODE], 'the right password with another six-digit code is refused');
    await card.getByLabel('Username', { exact: true }).fill('bob');
    await submitCard(page, FAKE_PASSWORD, FAKE_LOCKED_CODE);
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED_WITH_CODE], 'another login name with the right proofs is refused');
    await card.getByLabel('Username', { exact: true }).fill(FAKE_LOCKED_LOGIN);
    const reloaded = page.waitForEvent('load');
    await password.fill(FAKE_PASSWORD);
    // Six digits with spaces around them, as an autofill that ignores maxlength places them.
    await code.evaluate((input, value) => { input.value = value; }, ` ${FAKE_LOCKED_CODE} `);
    await button(page, 'Sign in').click();
    await reloaded;
    assert.deepEqual(bodyMismatches(callsTo(calls, '/login'), [
      { login: FAKE_LOCKED_LOGIN, password: FAKE_PASSWORD }, { login: FAKE_LOCKED_LOGIN, password: 'not the password' }, { login: FAKE_LOCKED_LOGIN, password: 'not the password', totp: '123456' },
      { login: FAKE_LOCKED_LOGIN, password: FAKE_PASSWORD, totp: WRONG_SIX_DIGITS }, { login: 'bob', password: FAKE_PASSWORD, totp: FAKE_LOCKED_CODE },
      { login: FAKE_LOCKED_LOGIN, password: FAKE_PASSWORD, totp: FAKE_LOCKED_CODE }]), [], 'the requests carried exactly the trimmed code, or none');
  });

  await run('login: a field that appears while a sign-in is in flight is disabled until it settles; after a successful sign-in the card stays disabled and empty until the reload', async ({ page, calls, open }) => {
    await open('login-locked-policy-held');
    const card = loginCard(page), code = card.locator('input[name="totp"]'), fake = action => page.evaluate(action);
    const pending = count => page.waitForFunction(expected => window.__accountFake.state.pending.length === expected, count);
    await pending(1);
    await card.getByLabel('Username', { exact: true }).fill(FAKE_LOCKED_LOGIN);
    await submitCard(page, FAKE_PASSWORD, null);
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED]);
    assert.equal(await code.count(), 0, 'no field while the policy read is pending');
    await fake(() => { window.__accountFake.state.hold = 'POST /login'; });
    await card.getByLabel('Password', { exact: true }).fill(FAKE_PASSWORD);
    await button(page, 'Sign in').click();
    await pending(2);
    await fake(() => window.__accountFake.state.releaseAt(0));
    await code.waitFor();
    await card.getByRole('link', { name: 'Forgot password?', exact: true }).waitFor();
    assert.deepEqual([await code.isDisabled(), await code.inputValue() === ''], [true, true], 'the field appears disabled and empty during the sign-in in flight');
    await fake(() => window.__accountFake.state.release());
    await page.locator('form[data-account-login]:not([aria-busy="true"])').waitFor({ state: 'attached' });
    assert.equal(await code.isDisabled(), false, 'enabled once the request settled');
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED], 'the request in flight carried no code');
    await fake(() => { window.__accountFake.state.hold = 'POST /login'; });
    await card.getByLabel('Password', { exact: true }).fill(FAKE_PASSWORD);
    await code.fill(FAKE_LOCKED_CODE);
    await button(page, 'Sign in').click();
    await pending(1);
    assert.deepEqual([await code.inputValue() === '', await code.isDisabled()], [true, true], 'no code in the document while the successful sign-in is in flight');
    // The reload is held at its document request; the next document is a signed-in scenario, as after a real sign-in. The
    // card's state is taken when the page starts to unload (Playwright's own evaluation would wait for the navigation).
    let takeSnapshot = null, reloadRequested = null, releaseReload = null;
    const snapshot = new Promise(resolve => { takeSnapshot = resolve; }), requested = new Promise(resolve => { reloadRequested = resolve; });
    const released = new Promise(resolve => { releaseReload = resolve; });
    await page.exposeFunction('__cardAtUnload', value => takeSnapshot(value));
    await page.evaluate(() => {
      window.history.replaceState(null, '', '/?scenario=settings-profile&steps=0');
      window.addEventListener('beforeunload', () => {
        const form = document.querySelector('form[data-account-login]');
        window.__cardAtUnload({ enabled: [...form.elements].filter(control => !control.disabled).map(control => control.name || control.textContent),
          password: form.elements.namedItem('password').value === '', code: form.elements.namedItem('totp').value === '' });
      });
    });
    await page.route(url => url.pathname === '/', async route => { reloadRequested(); await released; await route.continue(); });
    const documentRequest = page.waitForRequest(request => request.isNavigationRequest());
    await fake(() => window.__accountFake.state.release());
    await documentRequest;
    await requested;
    // A deadline for a failure only: without the unload the snapshot never comes.
    assert.deepEqual(await Promise.race([snapshot, new Promise(resolve => { setTimeout(() => resolve('no unload'), STEP_TIMEOUT_MS); })]), { enabled: [], password: true, code: true }, 'after the successful answer the card stays disabled and empty while the page reloads');
    releaseReload();
    await page.locator('button.user-button').waitFor();
    assert.deepEqual(bodyMismatches(callsTo(calls, '/login'), [{ login: FAKE_LOCKED_LOGIN, password: FAKE_PASSWORD }, { login: FAKE_LOCKED_LOGIN, password: FAKE_PASSWORD },
      { login: FAKE_LOCKED_LOGIN, password: FAKE_PASSWORD, totp: FAKE_LOCKED_CODE }]), []);
  });

  await run('login: the code field stays through a further refusal, both sign-in pause notices and "Use a different account"', async ({ page, open }) => {
    await open('login-default');
    const card = loginCard(page), code = card.locator('input[name="totp"]'), mode = value => page.evaluate(login => { window.__accountFake.state.login = login; }, value);
    await card.getByRole('link', { name: 'Forgot password?', exact: true }).waitFor();
    await card.getByLabel('Username', { exact: true }).fill('alice');
    await mode('rejected');
    await submitCard(page, FAKE_PASSWORD, null);
    await code.waitFor();
    await mode('rate-limited');
    await submitCard(page, FAKE_PASSWORD, null);
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), ['Too many attempts', SIGN_IN_PAUSED]);
    assert.equal(await code.isVisible(), true, 'after the pause notice');
    await mode('totp');
    await submitCard(page, FAKE_PASSWORD, null);
    const step = page.locator('form[data-account-login-totp]');
    await step.waitFor();
    await mode('rate-limited');
    await step.getByLabel('6-digit code', { exact: true }).fill('123456');
    await button(page, 'Verify and sign in').click();
    await step.locator('[role="alert"] .notice').waitFor();
    assert.deepEqual(await noticeText(step.locator('[role="alert"]')), ['Too many attempts', SIGN_IN_PAUSED], 'the second step pauses with the same sentence');
    await button(page, 'Use a different account').click();
    await card.waitFor();
    assert.equal(await code.isVisible(), true, 'after "Use a different account"');
    await mode('rejected');
    await submitCard(page, 'not the password', null);
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED]);
    assert.equal(await code.isVisible(), true, 'after a further refusal');
  });

  await run('login: after a refusal with a code, the second step and "Use a different account", a refusal without a code shows the two-part sentence', async ({ page, open }) => {
    await open('login-default');
    const card = loginCard(page), alert = card.locator('[data-account-login-error]'), mode = value => page.evaluate(login => { window.__accountFake.state.login = login; }, value);
    await card.getByRole('link', { name: 'Forgot password?', exact: true }).waitFor();
    await card.getByLabel('Username', { exact: true }).fill('alice');
    await mode('rejected');
    await submitCard(page, FAKE_PASSWORD, null);
    await card.locator('input[name="totp"]').waitFor();
    await submitCard(page, 'not the password', '123456');
    assert.deepEqual(await noticeText(alert), [null, LOGIN_REJECTED_WITH_CODE]);
    await mode('totp');
    await submitCard(page, FAKE_PASSWORD, null);
    await page.locator('form[data-account-login-totp]').waitFor();
    await button(page, 'Use a different account').click();
    await card.waitFor();
    await mode('rejected');
    await submitCard(page, 'not the password', null);
    assert.deepEqual(await noticeText(alert), [null, LOGIN_REJECTED], 'the sentence follows the attempt just sent');
  });

  await run('login: without the policy endpoint a refusal offers no code field', async ({ page, calls, open }) => {
    await open('login-legacy');
    await page.evaluate(() => { window.__accountFake.state.login = 'rejected'; });
    const card = loginCard(page);
    await card.getByLabel('Username', { exact: true }).fill('alice');
    await submitCard(page, FAKE_PASSWORD, null);
    assert.deepEqual(await noticeText(card.locator('[data-account-login-error]')), [null, LOGIN_REJECTED]);
    assert.equal(callsTo(calls, '/policy').length, 1, 'the policy read has answered (404) before the refusal');
    assert.equal(await card.locator('input[name="totp"]').count(), 0);
  });

  await run('recovery: a refusal says that recovery pauses after repeated failures; the pause notice is the short sentence', async ({ page, open }) => {
    await open('recover-rejected');
    const form = page.locator('form[data-view="recover"]');
    const attempt = async () => {
      await form.getByLabel('Username', { exact: true }).fill('alice');
      await form.getByLabel('Authenticator code', { exact: true }).fill('204817');
      await form.getByLabel('New password', { exact: true }).fill('a-new-long-password');
      await button(page, 'Set new password and sign in').click();
    };
    await attempt();
    await form.locator('[role="alert"] .notice-danger').waitFor();
    assert.deepEqual(await noticeText(form.locator('[role="alert"]')), [null, RECOVERY_REJECTED]);
    await page.evaluate(() => { window.__accountFake.state.recover = 'rate-limited'; });
    await attempt();
    await form.locator('[role="alert"] .notice-title').waitFor();
    assert.deepEqual(await noticeText(form.locator('[role="alert"]')), ['Too many attempts', RECOVERY_PAUSED]);
  });

  await run('signup shows QR and manual key and ends in pending approval without storing a secret', async ({ page, calls, open }) => {
    await open('signup-default');
    const qr = page.getByRole('img', { name: 'QR code with the authenticator set-up key' });
    assert.ok(await qr.locator('i').count() > 21 * 21, 'the QR is rendered as DOM cells');
    const key = (await page.getByLabel('Authenticator set-up key', { exact: true }).innerText()).replace(/\s/g, '');
    assert.match(key, /^[A-Z2-7]{32}$/);
    assert.equal(await page.getByRole('checkbox', { name: /Also require a code at every sign-in/ }).isChecked(), false, 'the switch is off by default');
    await page.getByLabel('Username', { exact: true }).fill('bob');
    await page.getByLabel('E-mail', { exact: true }).fill('bob@example.org');
    await page.getByLabel('Password', { exact: true }).fill('hunter2hunter2');
    await page.getByLabel('Enter the 6-digit code the app shows', { exact: true }).fill('731905');
    await button(page, 'Create account').click();
    await page.getByRole('heading', { name: 'Account created — waiting for approval' }).waitFor();
    assert.deepEqual(callsTo(calls, '/signup').map(call => call.body), [{ username: 'bob', email: 'bob@example.org', password: 'hunter2hunter2', totpSecret: key, totpCode: '731905', requireTotp: false }]);
    const stored = await storageText(page);
    assert.equal(stored.includes(key) || stored.includes('hunter2hunter2'), false);
  });

  await run('enrollment code is consumed from the fragment and removed from the URL', async ({ page, calls }) => {
    await page.goto(`${server.origin}/?scenario=signup-enroll&steps=0#account-enroll=Zk3vQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM`);
    await page.getByRole('heading', { name: 'Finish setting up your account' }).waitFor();
    assert.equal(await page.evaluate(() => location.href.includes('account-enroll')), false);
    assert.deepEqual(callsTo(calls, '/enrollments/inspect').map(call => call.body), [{ code: 'Zk3vQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM' }]);
    assert.equal(await page.getByLabel('Username', { exact: true }).inputValue(), 'carol');
    assert.equal(await page.getByLabel('Username', { exact: true }).getAttribute('readonly'), '');
  });

  await run('Chronicle offers OperateJobs as a separate, explained choice tied to Read; Haystack and Manure forms are unchanged', async ({ page, calls, open }) => {
    for (const app of ['haystack', 'manure']) {
      await open('settings-tokens', `&app=${app}`);
      await button(page, 'New token').click();
      await page.getByText('Full API access').waitFor();
      assert.equal(await page.getByRole('group', { name: 'Indexing operations', exact: true }).count(), 0, app);
      await button(page, 'Cancel').click();
    }
    await open('settings-tokens');
    await button(page, 'New token').click();
    const operations = page.getByRole('group', { name: 'Indexing operations', exact: true });
    assert.match(await operations.innerText(), /List your indexing jobs, retry one, and run Retry failed, which can start many model calls\. Nothing else \(no purge, sharing or token changes\)\. Needs Read\./);
    assert.equal(await page.getByRole('group', { name: 'Permissions', exact: true }).getByRole('checkbox', { name: /^OperateJobs/ }).count(), 0);
    const operate = operations.getByRole('checkbox', { name: /^OperateJobs/ }), read = page.getByRole('checkbox', { name: /^Read —/ });
    assert.equal(await operate.isChecked(), false, 'unchecked by default');
    await operate.check(); assert.equal(await read.isChecked(), true, 'checking it checks Read');
    await read.uncheck(); assert.equal(await operate.isChecked(), false, 'unchecking Read unchecks it');
    await page.getByRole('checkbox', { name: /^Ingest —/ }).uncheck(); await operate.check();
    await page.getByLabel('Name', { exact: true }).fill('job-agent');
    await button(page, 'Create token').click();
    await page.locator('[data-account-secret]').waitFor();
    assert.deepEqual(callsTo(calls, '/tokens').map(call => call.body), [{ name: 'job-agent', scopes: ['Read', 'OperateJobs'] }]);
    assert.ok(calls.length > 0 && calls.every(call => call.scopes === 'all'), 'every account request asks for every scope');
  });

  await run('token secret survives blur/focus, Escape, section change and Back until it is acknowledged', async ({ page, calls }) => {
    await page.goto(`${server.origin}/?scenario=settings-tokens&steps=0#/archive`);
    await page.getByRole('heading', { name: 'Host view' }).waitFor();
    await page.locator('[data-account-settings]').click();
    await page.getByRole('heading', { name: 'Profile' }).waitFor();
    assert.equal(await page.getByRole('heading', { name: 'Host view' }).isHidden(), true, 'the account page covers the host main');
    await page.getByRole('link', { name: /^Access tokens/ }).click();
    await page.locator('table[data-list="tokens"] tr[data-row-id]').first().waitFor();
    await button(page, 'New token').click();
    const formTop = await page.locator('[data-account-token-form]').evaluate(node => node.getBoundingClientRect().top);
    await page.getByLabel('Name', { exact: true }).fill('laptop-cli');
    await button(page, 'Create token').click();
    const secret = page.getByLabel('One-time token secret', { exact: true });
    await secret.waitFor();
    assert.equal(await page.locator('[data-account-secret]').evaluate(node => node.getBoundingClientRect().top), formTop, 'the secret panel takes the place of the form');
    assert.equal(await secret.inputValue() === FAKE_TOKEN_SECRET, false, 'masked by default');
    assert.equal(await button(page, 'I have saved it').isDisabled(), true);
    await page.evaluate(() => { window.dispatchEvent(new Event('blur')); window.dispatchEvent(new Event('focus')); });
    await page.keyboard.press('Escape');
    await page.getByRole('link', { name: 'Profile' }).click();
    await dialog(page, 'Hide the secret for good?').waitFor();
    await button(page, 'Keep it visible').click();
    await page.evaluate(() => history.back());
    await dialog(page, 'Hide the secret for good?').waitFor();
    await button(page, 'Keep it visible').click();
    assert.equal(await page.evaluate(() => location.hash), '#account/tokens');
    await button(page, 'Reveal').click();
    assert.equal(await secret.inputValue(), FAKE_TOKEN_SECRET, 'the same secret is still there');
    await button(page, 'I have saved it').click();
    await button(page, 'Yes, I have saved it').click();
    await page.locator('[data-account-secret]').waitFor({ state: 'detached' });
    await page.evaluate(() => history.back());
    await page.getByRole('heading', { name: 'Host view' }).waitFor();
    assert.equal(callsTo(calls, '/tokens').length, 1);
    assert.equal((await storageText(page)).includes(FAKE_TOKEN_SECRET), false);
  });

  // Section ownership (README "Section ownership"): for every flow that shows a one-time value or asks for a
  // proof, (a) leaving with the prompt open discards it, (b) leaving while its request is in flight is held and every
  // control that would re-open, re-submit or discard it is disabled, (c) so is a fragment change plus a DOM mutation
  // in one task; the result then appears in the active view, after exactly one request per attempt.
  const link = async page => { await button(page, 'Copy link').click(); await button(page, 'I have sent it').click(); await button(page, 'Yes, I have sent it').click(); };
  const post = path => call => call.method === 'POST' && call.path === path;
  const named = (page, name) => page.getByRole('button', { name, exact: true });
  const FLOWS = [
    { flow: 'token mint', view: 'tokens', scenario: 'settings-tokens', hash: '#account/tokens', away: '#account/profile', hold: 'POST /tokens', isSubmit: post('/tokens'), ready: 'table[data-list="tokens"] tr[data-row-id]', prompt: '[data-account-token-form]', keeps: false,
      open: async page => { await button(page, 'New token').click(); await page.getByLabel('Name', { exact: true }).fill('laptop-cli'); },
      submit: 'Create token', blocked: ['New token', 'Create token', 'Cancel'], result: page => page.locator('[data-account-secret]'),
      acknowledge: async page => { await button(page, 'Reveal').click(); await button(page, 'I have saved it').click(); await button(page, 'Yes, I have saved it').click(); } },
    { flow: 'invitation', view: 'users', scenario: 'users-default', hash: '#account/users', away: '#account/profile', hold: 'POST /admin/enrollments', isSubmit: post('/admin/enrollments'), ready: 'tr[data-row-id="erin"]', prompt: '[data-account-enroll-form]', keeps: false,
      open: async page => { await button(page, 'Enroll user').click(); await page.getByLabel('Username', { exact: true }).fill('zoe'); },
      submit: 'Create invitation link', blocked: ['Enroll user', 'Create invitation link', 'Cancel', 'Actions for erin'], result: page => page.locator('[data-account-link]'), acknowledge: link },
    { flow: 'credential reset', view: 'users', scenario: 'users-default', hash: '#account/users', away: '#account/profile', hold: 'POST /admin/users/erin/reset', isSubmit: post('/admin/users/erin/reset'), ready: 'tr[data-row-id="erin"]', prompt: 'dialog[open]', keeps: false,
      open: async page => { await button(page, 'Actions for erin').click(); await page.getByRole('menuitem', { name: 'Reset credentials…' }).click(); await page.getByLabel('Your current password').fill(FAKE_PASSWORD); },
      submit: 'Create reset link', blocked: ['Create reset link', 'Cancel', 'Actions for erin', 'Enroll user'], result: page => page.locator('[data-account-link]'), acknowledge: link },
    { flow: 'admin flag with password proof', view: 'users', scenario: 'users-default', hash: '#account/users', away: '#account/profile', hold: 'POST /admin/users/erin/admin', isSubmit: post('/admin/users/erin/admin'), ready: 'tr[data-row-id="erin"]', prompt: 'dialog[open]', keeps: false,
      open: async page => { await button(page, 'Actions for erin').click(); await page.getByRole('menuitem', { name: 'Grant admin…' }).click(); await page.getByLabel('Your current password').fill(FAKE_PASSWORD); },
      submit: 'Grant admin', blocked: ['Grant admin', 'Cancel', 'Actions for mallory'], result: page => page.getByText('erin is now an administrator'), acknowledge: null },
    // Same-section repeated replacement: re-opening the card or toggling while the replacement is pending is impossible.
    { flow: 'authenticator replacement', view: 'two-factor', scenario: 'settings-totp', hash: '#account/two-factor', away: '#account/tokens', hold: 'POST /profile/totp', isSubmit: post('/profile/totp'), ready: '[data-view="two-factor"]', prompt: '[data-account-totp-replace]', keeps: false,
      open: async page => { await button(page, 'Replace authenticator…').click(); await page.getByLabel('Current password', { exact: true }).fill(FAKE_PASSWORD); await page.getByLabel('Code from the new entry', { exact: true }).fill('123456'); },
      submit: 'Replace authenticator', blocked: ['Replace authenticator…', 'Replace authenticator', 'Cancel', 'Require a code at every sign-in'], result: page => page.getByText('Authenticator replaced'), acknowledge: null },
    { flow: 'signup with generated secret', view: 'signup-pending', scenario: 'signup-default', hash: '#account/signup', away: '', hold: 'POST /signup', isSubmit: post('/signup'), ready: '[data-view="signup"]', prompt: '[data-view="signup"]', keeps: false,
      open: async page => { await page.getByLabel('Username', { exact: true }).fill('bob'); await page.getByLabel('E-mail', { exact: true }).fill('bob@example.org'); await page.getByLabel('Password', { exact: true }).fill('hunter2hunter2'); await page.getByLabel('Enter the 6-digit code the app shows', { exact: true }).fill('731905'); },
      submit: 'Create account', blocked: ['Create account'], result: page => page.getByRole('heading', { name: 'Account created — waiting for approval' }), acknowledge: null },
    // The landing keeps its single-use code until "Go to sign-in", so leaving with the form open keeps the form.
    { flow: 'enrollment redemption', view: 'enrollment', scenario: 'signup-enroll', hash: '', away: '#account/signup', hold: 'POST /enrollments/redeem', isSubmit: post('/enrollments/redeem'), ready: '[data-view="enrollment"]', prompt: '[data-view="enrollment"]', keeps: true,
      open: async page => { await page.getByLabel('E-mail', { exact: true }).fill('carol@example.org'); await page.getByLabel('Password', { exact: true }).fill('hunter2hunter2'); await page.getByLabel('Enter the 6-digit code the app shows', { exact: true }).fill(FAKE_WRONG_CODE); },
      submit: 'Create account and sign in', blocked: ['Create account and sign in'], result: page => page.getByText('That code does not match this key'), acknowledge: null },
    { flow: 'recovery', view: 'recover', scenario: 'recover-rejected', hash: '#account/recover', away: '', hold: 'POST /recover', isSubmit: post('/recover'), ready: '[data-view="recover"]', prompt: '[data-view="recover"]', keeps: false,
      open: async page => { await page.getByLabel('Username', { exact: true }).fill('alice'); await page.getByLabel('Authenticator code', { exact: true }).fill('204817'); await page.getByLabel('New password', { exact: true }).fill('a-new-long-password'); },
      submit: 'Set new password and sign in', blocked: ['Set new password and sign in'], result: page => page.getByText('Recovery was not accepted'), acknowledge: null },
    { flow: 'login second step', view: 'login-totp', scenario: 'login-totp', hash: '', away: '#account/signup', hold: 'POST /login', isSubmit: call => call.method === 'POST' && call.path === '/login' && call.body.totp !== undefined, ready: 'form[data-account-login]', prompt: '[data-account-login-totp]', keeps: false,
      open: async page => { await page.getByLabel('Username', { exact: true }).fill('alice'); await page.getByLabel('Password', { exact: true }).fill(FAKE_PASSWORD); await button(page, 'Sign in').click(); await page.getByLabel('6-digit code', { exact: true }).fill(FAKE_WRONG_CODE); },
      submit: 'Verify and sign in', blocked: ['Verify and sign in', 'Use a different account'], result: page => page.getByText('That code did not match'), acknowledge: null }
  ];
  const submits = (calls, row) => calls.filter(row.isSubmit).length;
  const leaveTo = (page, target, mutate) => page.evaluate(([hash, withMutation]) => { location.hash = hash; if (withMutation) document.body.append(document.createElement('span')); }, [target, mutate]);
  async function load(page, row) {
    await page.goto(`${server.origin}/?scenario=${row.scenario}&steps=0`);
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
    await page.locator(row.ready).first().waitFor();
  }
  async function submitHeld(page, row, calls) {
    await row.open(page);
    await page.evaluate(hold => { window.__accountFake.state.hold = hold; }, row.hold);
    const before = submits(calls, row);
    await button(page, row.submit).click();
    await page.waitForFunction(() => window.__accountFake.state.pending.length > 0);
    const prompts = await page.locator(row.prompt).count();
    for (const name of row.blocked) {
      const control = named(page, name).or(page.getByRole('checkbox', { name: new RegExp(`^${name}`) })).first();
      assert.equal(await control.isDisabled(), true, `${row.flow}: “${name}” is disabled while the request is pending`);
      await control.evaluate(node => node.click());
    }
    assert.equal(await page.locator(row.prompt).count(), prompts, `${row.flow}: the submitted prompt is neither replaced nor discarded`);
    assert.equal(submits(calls, row), before + 1, `${row.flow}: exactly one request`);
  }
  async function heldThenShown(page, row, mutate) {
    const toasts = await page.getByText(HOLD_PREFIX).count();
    await leaveTo(page, row.away, mutate);
    await page.waitForFunction(count => [...document.querySelectorAll('.toast')].filter(node => node.textContent.startsWith('A request on this page is still running')).length > count, toasts);
    assert.equal(await page.evaluate(() => location.hash), row.hash, `${row.flow}: the fragment is put back`);
    await page.evaluate(() => window.__accountFake.state.release());
    await row.result(page).waitFor({ state: 'visible' });
    assert.equal(await page.evaluate(() => location.hash), row.hash, `${row.flow}: the result is shown in its own view`);
    assert.equal(await page.locator(`[data-view="${row.view}"]`).isVisible(), true, `${row.flow}: its view is the visible one`);
    if (row.acknowledge !== null) await row.acknowledge(page);
  }
  await run('section ownership: prompts are discarded on leaving, pending requests hold navigation and block re-entry, results land in the active view', async ({ page, calls }) => {
    for (const row of FLOWS) {
      await load(page, row);
      await row.open(page);
      await leaveTo(page, row.away, false);
      if (!row.keeps) await page.locator(row.prompt).first().waitFor({ state: 'detached' });
      await leaveTo(page, row.hash, false);
      await page.locator(row.ready).first().waitFor();
      assert.equal(await page.locator(row.prompt).count(), row.prompt.startsWith('[data-view') ? 1 : 0, `${row.flow}: (a) the prompt was discarded`);
      assert.equal(submits(calls, row), 0, `${row.flow}: (a) nothing was submitted`);
      if (row.keeps) await load(page, row);
      await submitHeld(page, row, calls);
      await heldThenShown(page, row, false);
      await load(page, row);
      await submitHeld(page, row, calls);
      await heldThenShown(page, row, true);
      assert.equal(submits(calls, row), 2, `${row.flow}: one request per attempt`);
      calls.length = 0;
    }
  });

  // A frame-bounded settle for work that follows an already-delivered fake response (no fixed time).
  const settle = page => page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  await run('account:invalidate re-reads authority: same owner keeps the secret, a lost owner tears down with a notice', async ({ page, calls }) => {
    await load(page, FLOWS[0]);
    await FLOWS[0].open(page); await button(page, 'Create token').click();
    await page.locator('[data-account-secret]').waitFor();
    const reads = () => calls.filter(call => call.method === 'GET' && call.path === '').length;
    const before = reads();
    await page.evaluate(() => { window.__accountFake.state.hold = 'GET '; document.dispatchEvent(new Event('account:invalidate')); });
    await page.waitForFunction(() => window.__accountFake.state.pending.length > 0);
    assert.equal(reads(), before + 1, 'authority is re-read before anything else happens');
    assert.equal(await page.locator('[data-account-secret]').isVisible(), true, 'nothing is torn down while the read is in flight');
    await page.evaluate(() => window.__accountFake.state.release());
    await settle(page);
    assert.equal(await page.locator('[data-account-secret]').isVisible(), true, 'the same owner keeps the secret');
    await page.evaluate(() => { window.__accountFake.state.user = { id: 'bob', login: 'bob', displayName: 'bob', actor: 'actor-bob' }; document.dispatchEvent(new Event('account:invalidate')); });
    await page.getByText('The secret of token “laptop-cli” is no longer available').waitFor();
    assert.equal(await page.locator('[data-account-secret]').count(), 0);
    await load(page, FLOWS[1]);
    await FLOWS[1].open(page); await button(page, 'Create invitation link').click();
    await page.locator('[data-account-link]').waitFor();
    await page.evaluate(() => { window.__accountFake.state.signedIn = false; document.dispatchEvent(new Event('account:invalidate')); });
    await page.getByText('The invitation link for “zoe” is no longer available').waitFor();
    await page.getByText('You were signed out').waitFor();
  });

  await run('sign-out passes the guard; row-menu listeners are released by section teardown', async ({ page, calls }) => {
    await page.addInitScript(() => {
      const live = new Set(), add = EventTarget.prototype.addEventListener, remove = EventTarget.prototype.removeEventListener;
      const tracked = (target, type, options) => target === document && type === 'click' && (options === true || (typeof options === 'object' && options !== null && options.capture === true));
      EventTarget.prototype.addEventListener = function (type, listener, options) { if (tracked(this, type, options)) live.add(listener); return add.call(this, type, listener, options); };
      EventTarget.prototype.removeEventListener = function (type, listener, options) { if (tracked(this, type, options)) live.delete(listener); return remove.call(this, type, listener, options); };
      window.__captureClicks = () => live.size;
    });
    const captures = () => page.evaluate(() => window.__captureClicks());
    await load(page, FLOWS[1]);
    await button(page, 'Actions for erin').click();
    assert.equal(await captures(), 1);
    await leaveTo(page, '#account/profile', true);
    await page.getByRole('heading', { name: 'Profile' }).waitFor();
    assert.equal(await captures(), 0, 'leaving the section closes the open menu');
    await leaveTo(page, '#account/users', false);
    await button(page, 'Actions for erin').click();
    await page.evaluate(() => { window.__accountFake.state.user = { id: 'bob', login: 'bob', displayName: 'bob', actor: 'actor-bob' }; document.dispatchEvent(new Event('account:invalidate')); });
    await page.getByText('The signed-in account changed').waitFor();
    assert.equal(await captures(), 0, 'a forced teardown closes the open menu');
    await page.mouse.click(5, 5);
    await load(page, FLOWS[0]);
    await FLOWS[0].open(page); await button(page, 'Create token').click();
    await page.locator('[data-account-secret]').waitFor();
    await page.evaluate(() => document.addEventListener('account:changed', () => { window.__changed = true; }));
    await button(page, 'Sign out').click();
    await dialog(page, 'Hide the secret for good?').waitFor();
    await button(page, 'Keep it visible').click();
    assert.equal(calls.filter(post('/logout')).length, 0);
    await button(page, 'Sign out').click();
    await button(page, 'Yes, I have saved it').click();
    await page.getByText('Sign in again to continue.').waitFor();
    assert.deepEqual(calls.filter(post('/logout')).map(call => call.actor), ['actor-alice']);
    assert.equal(await page.evaluate(() => window.__changed), true);
  });

  // Interleavings of the sequencer (README "Interleavings"): each row starts two asynchronous flows against
  // deferred responses and checks the outcome the table states.
  const mintShown = async page => { await FLOWS[0].open(page); await button(page, 'Create token').click(); await page.locator('[data-account-secret]').waitFor(); };
  const hold = (page, key) => page.evaluate(value => { window.__accountFake.state.hold = value; }, key);
  const pendingCount = (page, count) => page.waitForFunction(n => window.__accountFake.state.pending.length === n, count);
  const invalidate = (page, detail) => page.evaluate(value => document.dispatchEvent(value === null ? new Event('account:invalidate') : new CustomEvent('account:invalidate', { detail: value })), detail);
  const secretValue = page => page.getByLabel('One-time token secret', { exact: true });
  const tokenPosts = calls => calls.filter(post('/tokens')).length, logoutPosts = calls => calls.filter(post('/logout')).length;
  const holdToast = async page => { await page.getByText(HOLD_PREFIX).first().waitFor(); };
  const PAIRS = [
    { pair: 'sign-out held × mint attempt and navigation', run: async (page, calls) => {
      await hold(page, 'GET ');
      await button(page, 'Sign out').click();
      await pendingCount(page, 1);
      assert.equal(await button(page, 'New token').isDisabled(), true);
      await button(page, 'New token').evaluate(node => node.click());
      await leaveTo(page, '#account/profile', true);
      await holdToast(page);
      assert.equal(await page.evaluate(() => location.hash), '#account/tokens');
      await page.evaluate(() => window.__accountFake.state.release());
      await page.getByText('Sign in again to continue.').waitFor();
      assert.deepEqual([tokenPosts(calls), logoutPosts(calls)], [0, 1]);
    } },
    { pair: 'mint held × sign-out attempt', run: async (page, calls) => {
      await FLOWS[0].open(page); await hold(page, 'POST /tokens'); await button(page, 'Create token').click();
      await pendingCount(page, 1);
      await button(page, 'Sign out').click();
      await holdToast(page);
      await page.evaluate(() => window.__accountFake.state.release());
      await page.locator('[data-account-secret]').waitFor();
      assert.deepEqual([tokenPosts(calls), logoutPosts(calls)], [1, 0]);
    } },
    { pair: 'mint held × invalidate (same owner)', run: async (page, calls) => {
      await FLOWS[0].open(page); await hold(page, 'POST /tokens'); await button(page, 'Create token').click();
      await pendingCount(page, 1);
      await invalidate(page, null);
      await page.evaluate(() => window.__accountFake.state.release());
      await page.locator('[data-account-secret]').waitFor();
      assert.equal(await button(page, 'Reveal').isDisabled(), false);
      assert.equal(tokenPosts(calls), 1);
    } },
    { pair: 'sign-out × sign-out (double click)', run: async (page, calls) => {
      await hold(page, 'POST /logout');
      await button(page, 'Sign out').click();
      await pendingCount(page, 1);
      await button(page, 'Sign out').click();
      await holdToast(page);
      await page.evaluate(() => window.__accountFake.state.release());
      await page.getByText('Sign in again to continue.').waitFor();
      assert.equal(logoutPosts(calls), 1);
    } },
    { pair: 'invalidate × invalidate: a stale 401 after a newer success is discarded', run: async page => {
      await mintShown(page);
      await hold(page, 'GET ');
      await invalidate(page, null); await pendingCount(page, 1);
      await invalidate(page, null); await pendingCount(page, 2);
      await page.evaluate(() => window.__accountFake.state.releaseAt(1));
      await settle(page);
      await page.evaluate(() => { window.__accountFake.state.signedIn = false; window.__accountFake.state.release(); });
      await settle(page);
      assert.equal(await secretValue(page).isVisible(), true, 'the older 401 does not tear down');
      assert.equal(await page.getByText('You were signed out').count(), 0);
      assert.equal(await button(page, 'Reveal').isDisabled(), false);
    } },
    { pair: 'invalidate × invalidate: a stale success after a newer 401 cannot revive the area', run: async page => {
      await mintShown(page);
      await hold(page, 'GET ');
      await invalidate(page, null); await pendingCount(page, 1);
      await page.evaluate(() => { window.__accountFake.state.signedIn = false; });
      await invalidate(page, null); await pendingCount(page, 2);
      await page.evaluate(() => window.__accountFake.state.releaseAt(1));
      await page.getByText('The secret of token “laptop-cli” is no longer available').waitFor();
      await page.evaluate(() => { window.__accountFake.state.signedIn = true; window.__accountFake.state.release(); });
      await settle(page);
      assert.equal(await page.locator('[data-account-secret]').count(), 0);
      assert.equal(await page.getByText('You were signed out').isVisible(), true);
    } },
    { pair: 'invalidate × transport failure: values masked, Reveal/Copy/writes disabled until reconnect', run: async page => {
      await mintShown(page);
      await button(page, 'Reveal').click();
      assert.equal(await secretValue(page).inputValue(), FAKE_TOKEN_SECRET);
      await page.evaluate(() => { window.__accountFake.state.account = 'down'; });
      await invalidate(page, null);
      await page.locator('[data-account-unverified]').waitFor();
      assert.notEqual(await secretValue(page).inputValue(), FAKE_TOKEN_SECRET, 're-masked');
      for (const name of ['Reveal', 'Copy secret', 'New token']) assert.equal(await button(page, name).isDisabled(), true, `${name} disabled`);
      await page.evaluate(() => { window.__accountFake.state.account = 'ok'; window.dispatchEvent(new Event('online')); });
      await page.locator('[data-account-unverified]').waitFor({ state: 'detached' });
      await button(page, 'Reveal').click();
      assert.equal(await secretValue(page).inputValue(), FAKE_TOKEN_SECRET, 'the value was kept');
    } },
    { pair: "invalidate with reason 'signed-out': scrubbed at once, no read", run: async (page, calls) => {
      await mintShown(page);
      const reads = calls.filter(call => call.method === 'GET' && call.path === '').length;
      await invalidate(page, { reason: 'signed-out' });
      assert.equal(await page.locator('[data-account-secret]').count(), 0);
      await page.getByText('The secret of token “laptop-cli” is no longer available').waitFor();
      assert.equal(calls.filter(call => call.method === 'GET' && call.path === '').length, reads);
    } },
    { pair: 'sign-out held × owner replaced: no /logout for the new owner', run: async (page, calls) => {
      await hold(page, 'GET ');
      await button(page, 'Sign out').click();
      await pendingCount(page, 1);
      await page.evaluate(() => { const state = window.__accountFake.state; state.user = { id: 'bob', login: 'bob', displayName: 'bob', actor: 'actor-bob' }; state.release(); });
      await page.getByText('The signed-in account changed').waitFor();
      assert.equal(logoutPosts(calls), 0);
    } },
    { pair: 'background profile reload × authenticator replacement: the submitted form survives', scenario: 'settings-totp', ready: '[data-view="two-factor"]', run: async (page, calls) => {
      await page.getByRole('checkbox', { name: /^Require a code at every sign-in/ }).click();
      await page.getByLabel('Authenticator code', { exact: true }).fill('123456');
      await hold(page, 'GET /profile');
      await button(page, 'Require codes').click();
      await pendingCount(page, 1);
      // The toggle's own owner check is released; its success starts the background reload, which is held.
      await page.evaluate(() => { const state = window.__accountFake.state; state.release(); state.hold = 'GET /profile'; });
      await page.locator('dialog[open]').waitFor({ state: 'detached' });
      await pendingCount(page, 1);
      await FLOWS[4].open(page);
      const key = await page.getByLabel('Authenticator set-up key', { exact: true }).innerText();
      await button(page, 'Replace authenticator').click();
      await pendingCount(page, 2);
      await page.evaluate(() => window.__accountFake.state.releaseAt(0));
      await settle(page);
      assert.equal(await page.locator('[data-account-totp-replace]').count(), 1, 'the reload does not rebuild the section under the write');
      assert.equal(await page.getByLabel('Authenticator set-up key', { exact: true }).innerText(), key, 'the generated key is unchanged');
      await page.evaluate(() => window.__accountFake.state.release());
      await page.getByText('Authenticator replaced').waitFor();
      assert.equal(calls.filter(post('/profile/totp')).length, 1);
    } },
    { pair: 'revoke preflight transport failure × shown secret: unverified, then recovered', run: async page => {
      await mintShown(page);
      await page.evaluate(() => { window.__accountFake.state.account = 'down'; });
      await button(page, 'Revoke ci-collector-02').click();
      await button(page, 'Revoke token').click();
      await page.locator('[data-account-unverified]').waitFor();
      for (const name of ['Reveal', 'Copy secret']) assert.equal(await button(page, name).isDisabled(), true, `${name} disabled`);
      assert.notEqual(await secretValue(page).inputValue(), FAKE_TOKEN_SECRET);
      await button(page, 'Cancel').click();
      await page.evaluate(() => { window.__accountFake.state.account = 'ok'; window.dispatchEvent(new Event('online')); });
      await page.locator('[data-account-unverified]').waitFor({ state: 'detached' });
      assert.equal(await button(page, 'Reveal').isDisabled(), false);
    } },
    { pair: 'unverified × authenticator replacement: key and QR hidden, Copy key disabled', scenario: 'settings-totp', ready: '[data-view="two-factor"]', run: async page => {
      await FLOWS[4].open(page);
      assert.equal(await page.locator('[data-account-qr]').isVisible(), true);
      await page.evaluate(() => { window.__accountFake.state.account = 'down'; });
      await invalidate(page, null);
      await page.locator('[data-account-unverified]').waitFor();
      assert.equal(await page.locator('[data-account-qr]').isHidden(), true);
      assert.equal(await page.locator('[data-account-totp-key]').isHidden(), true);
      assert.equal(await button(page, 'Copy key').isDisabled(), true);
      assert.equal(await button(page, 'Replace authenticator').isDisabled(), true);
    } },
    { pair: 'admin refresh × admin refresh: the newest list wins', scenario: 'users-default', ready: 'tr[data-row-id="erin"]', run: async page => {
      await page.evaluate(() => { const state = window.__accountFake.state; state.snapshot = true; state.hold = 'GET /admin/users'; });
      for (const name of ['bob', 'frank']) {
        await button(page, `Approve ${name}…`).click();
        await dialog(page, `Application of “${name}”`).getByRole('button', { name: 'Approve' }).click();
        await page.locator('dialog[open]').waitFor({ state: 'detached' });
      }
      await pendingCount(page, 2);
      await page.evaluate(() => window.__accountFake.state.releaseAt(1));
      await page.locator('tr[data-row-id="frank"]', { hasText: 'Active' }).waitFor();
      await page.evaluate(() => window.__accountFake.state.release());
      await settle(page);
      assert.equal(await page.locator('tr[data-row-id="frank"]', { hasText: 'Pending approval' }).count(), 0, 'the older snapshot does not roll the list back');
    } },
    { pair: 'failed sign-out × shown secret: nothing changes', run: async (page, calls) => {
      await page.evaluate(() => { window.__accountFake.state.logout = 'fail'; });
      await mintShown(page);
      await button(page, 'Reveal').click();
      await button(page, 'Sign out').click();
      await button(page, 'Yes, I have saved it').click();
      await dialog(page, 'Hide the secret for good?').getByText('Sign-out failed').waitFor();
      await button(page, 'Keep it visible').click();
      assert.equal(await secretValue(page).inputValue(), FAKE_TOKEN_SECRET);
      assert.equal(logoutPosts(calls), 1);
    } },
    { pair: "sign-out answer pending × sign-in on the host's login page: the sign-in request waits for it", run: async (page, calls) => {
      // The answer to /logout clears the session cookie; a sign-in answered before it would lose its new cookie. The
      // login asks for a second factor here, so that the page stays (no reload) after the answers.
      await page.evaluate(() => { window.__accountFake.state.login = 'totp'; });
      await hold(page, 'POST /logout');
      await button(page, 'Sign out').click();
      await pendingCount(page, 1);
      // The host shows its login page before that answer (Haystack: the server closes the live socket as it ends the session).
      await page.evaluate(() => {
        const mount = document.createElement('main');
        mount.setAttribute('data-account-auth', '');
        document.querySelector('[data-host-main]').remove();
        document.querySelector('[data-account-outlet]').replaceWith(mount);
      });
      await page.getByLabel('Username', { exact: true }).fill('alice');
      await page.getByLabel('Password', { exact: true }).fill(FAKE_PASSWORD);
      await button(page, 'Sign in').click();
      await page.getByText('Signing in…').or(page.getByText('Signing in as')).first().waitFor();
      assert.equal(await page.evaluate(() => window.__accountFake.calls.filter(call => call.path === '/login').length), 0, 'no sign-in request before the sign-out has its answer');
      await page.evaluate(() => window.__accountFake.state.release());
      await page.getByText('Signing in as').waitFor();
      assert.deepEqual(calls.filter(call => call.method === 'POST').map(call => call.path), ['/logout', '/login']);
    } }
  ];
  // Each row gets its own page: a row may end with a one-time value shown, whose beforeunload guard would hold a reload.
  await run('sequencer interleavings: one write-or-sign-out slot, newest authority read decides', async ({ page, calls, errors }) => {
    for (const row of PAIRS) {
      const rowPage = await page.context().newPage();
      rowPage.setDefaultTimeout(STEP_TIMEOUT_MS);
      rowPage.on('pageerror', error => errors.push(error.message));
      rowPage.on('dialog', native => { errors.push(`native ${native.type()} dialog`); void native.dismiss(); });
      await rowPage.exposeFunction('__accountCall', call => { calls.push(call); });
      await load(rowPage, row.scenario === undefined ? FLOWS[0] : { scenario: row.scenario, ready: row.ready });
      try { await row.run(rowPage, calls); } catch (cause) { cause.message = `${row.pair}: ${cause.message}`; throw cause; }
      await rowPage.close({ runBeforeUnload: false });
      calls.length = 0;
    }
  });

  await run('a one-time value arriving for an inactive section is reported and shown in its own section', async ({ page, errors, calls }) => {
    await page.goto(`${server.origin}/?scenario=settings-tokens&steps=0`);
    await page.locator('table[data-list="tokens"] tr[data-row-id]').first().waitFor();
    await submitHeld(page, FLOWS[0], calls);
    // Fault injection: blind the guard so that the section changes under the in-flight request.
    await page.evaluate(() => { Object.defineProperty(document.querySelector('[data-account-outlet]'), 'isConnected', { configurable: true, get: () => false }); location.hash = '#account/profile'; });
    await page.getByRole('heading', { name: 'Profile' }).waitFor();
    await page.evaluate(() => { delete document.querySelector('[data-account-outlet]').isConnected; window.__accountFake.state.release(); });
    await page.locator('[data-account-secret]').waitFor({ state: 'visible' });
    assert.equal(await page.evaluate(() => location.hash), '#account/tokens');
    assert.deepEqual(errors.splice(0), ["Account: a one-time value for section 'tokens' arrived while 'profile' is shown"]);
  });

  await run('uncertain creation warns in the form position and locks creation until the list is refreshed', async ({ page, calls, open }) => {
    await open('settings-tokens-uncertain');
    await page.locator('table[data-list="tokens"] tr[data-row-id]').first().waitFor();
    await button(page, 'New token').click();
    const formTop = await page.locator('[data-account-token-form]').evaluate(node => node.getBoundingClientRect().top);
    await page.getByLabel('Name', { exact: true }).fill('lost-reply-token');
    await button(page, 'Create token').click();
    const warning = page.locator('[data-account-uncertain]');
    await warning.waitFor();
    assert.equal(await warning.evaluate(node => node.getBoundingClientRect().top), formTop);
    assert.equal(await button(page, 'New token').isDisabled(), true);
    assert.equal(await button(page, 'Dismiss').isDisabled(), true);
    await button(page, 'Refresh list and check').click();
    await page.locator('tr[data-row-id]', { hasText: 'lost-reply-token' }).waitFor();
    await button(page, 'Dismiss').click();
    assert.equal(await button(page, 'New token').isDisabled(), false);
    assert.equal(callsTo(calls, '/tokens').length, 1, 'nothing is retried automatically');
  });

  await run('revoke confirms in an in-app dialog with Cancel focused', async ({ page, calls, open }) => {
    await open('settings-tokens');
    await button(page, 'Revoke ci-collector-02').click();
    const confirm = dialog(page, 'Revoke “ci-collector-02”?');
    await confirm.waitFor();
    assert.equal(await page.evaluate(() => document.activeElement.textContent), 'Cancel');
    await confirm.getByRole('button', { name: 'Revoke token' }).click();
    await confirm.waitFor({ state: 'detached' });
    await page.locator('tr[data-row-id="00000000-0000-4000-8000-000000300014"]').waitFor({ state: 'detached' });
    assert.deepEqual(calls.filter(call => call.path.endsWith('/revoke')).map(call => [call.path, call.actor]), [['/tokens/00000000-0000-4000-8000-000000300014/revoke', 'actor-alice']]);
  });

  await run('admin approves a pending applicant', async ({ page, calls, open }) => {
    await open('settings-password');
    await page.getByRole('button', { name: 'Change password' }).waitFor(); // a profile-dependent route replaces its placeholder
    await open('users-default');
    await button(page, 'Approve bob…').click();
    const application = dialog(page, 'Application of “bob”');
    await application.getByText('(not verified)').waitFor();
    await application.getByRole('button', { name: 'Approve' }).click();
    await page.locator('tr[data-row-id="bob"]', { hasText: 'Active' }).waitFor();
    assert.deepEqual(callsTo(calls, '/admin/users/bob/approve').map(call => [call.body, call.actor]), [[{}, 'actor-alice']]);
  });

  await run('admin flag change asks for the current password and keeps the prompt on rejection', async ({ page, calls, open }) => {
    await open('users-default');
    await button(page, 'Actions for erin').click();
    await page.getByRole('menuitem', { name: 'Grant admin…' }).click();
    const prompt = dialog(page, 'Make “erin” an administrator?');
    await prompt.getByLabel('Your current password').fill('not the password');
    await prompt.getByRole('button', { name: 'Grant admin' }).click();
    await prompt.getByText('Your password was not accepted.').waitFor();
    assert.equal(await prompt.getByLabel('Your current password').inputValue(), '', 'a proof password is used for one request only');
    await prompt.getByLabel('Your current password').fill(FAKE_PASSWORD);
    await prompt.getByRole('button', { name: 'Grant admin' }).click();
    await prompt.waitFor({ state: 'detached' });
    assert.deepEqual(callsTo(calls, '/admin/users/erin/admin').map(call => call.body), [{ admin: true, currentPassword: 'not the password' }, { admin: true, currentPassword: FAKE_PASSWORD }]);
  });

  await run('an unacknowledged reset link blocks further link-producing actions', async ({ page, calls, open }) => {
    await open('users-default');
    await button(page, 'Actions for erin').click();
    await page.getByRole('menuitem', { name: 'Reset credentials…' }).click();
    const prompt = dialog(page, 'Reset credentials of “erin”?');
    await prompt.getByLabel('Your current password').fill(FAKE_PASSWORD);
    await prompt.getByRole('button', { name: 'Create reset link' }).click();
    const panel = page.locator('[data-account-link]');
    await panel.getByText('Credential reset link for “erin”').waitFor();
    assert.equal(await button(page, 'Enroll user').isDisabled(), true);
    await button(page, 'Actions for mallory').click();
    assert.equal(await page.getByRole('menuitem', { name: 'Reset credentials…' }).isDisabled(), true);
    await page.keyboard.press('Escape');
    await panel.getByText('Credential reset link for “erin”').waitFor();
    assert.equal(callsTo(calls, '/admin/users/erin/reset').length + callsTo(calls, '/admin/users/mallory/reset').length, 1);
    // Codes are base64url: the field must draw '_' (the pinned Chromium dropped it in a 14 px DejaVu Sans Mono input).
    const field = panel.getByLabel('One-time link', { exact: true });
    const drawn = async text => { await field.evaluate((input, value) => { input.value = value; }, text); return createHash('sha256').update(await field.screenshot()).digest('hex'); };
    assert.notEqual(await drawn('AAAA____BBBB'), await drawn('AAAA    BBBB'), 'underscores of a one-time value are drawn');
  });

  await run('a pending reset link can be revoked in-app, also with invitations disabled', async ({ page, calls, open }) => {
    await open('users-signup-only');
    await page.locator('tr[data-row-id="ivan"]', { hasText: 'Reset link sent' }).waitFor();
    assert.equal(await button(page, 'Enroll user').count(), 0);
    await button(page, 'Actions for ivan').click();
    await page.getByRole('menuitem', { name: 'Revoke reset link…' }).click();
    const confirm = dialog(page, 'Revoke the reset link for “ivan”?');
    assert.equal(await page.evaluate(() => document.activeElement.textContent), 'Cancel');
    await confirm.getByRole('button', { name: 'Revoke link' }).click();
    await confirm.waitFor({ state: 'detached' });
    await page.locator('tr[data-row-id="ivan"]', { hasText: 'Reset link sent' }).waitFor({ state: 'detached' });
    assert.deepEqual(calls.filter(call => call.path.endsWith('/revoke')).map(call => [call.path, call.body, call.actor]), [['/admin/enrollments/enrollment-0002/revoke', {}, 'actor-alice']]);
  });

  const indexingCard = page => page.getByRole('region', { name: 'Indexing', exact: true });
  const indexingSwitch = page => indexingCard(page).getByRole('checkbox', { name: 'Index my data', exact: true });
  const overrideDialog = async (page, user) => {
    await button(page, `Actions for ${user}`).click();
    await page.getByRole('menuitem', { name: 'Indexing…', exact: true }).click();
    return dialog(page, `Indexing for “${user}”`);
  };
  const indexingPosts = (calls, path) => callsTo(calls, path).filter(call => call.method === 'POST').map(call => [call.body, call.actor]);

  await run('Profile opt-out and reset hold the write slot through a canonical read, without optimistic state', async ({ page, calls, open }) => {
    await open('settings-indexing');
    await indexingSwitch(page).waitFor();
    assert.equal(await indexingSwitch(page).isChecked(), true);
    await indexingCard(page).getByText('Server default: on.').waitFor();
    await indexingCard(page).getByText('Uploads, direct access and sharing don’t change.', { exact: false }).waitFor();
    assert.equal(await button(page, 'Use server default…').count(), 0);
    await page.getByLabel('E-mail', { exact: true }).fill('unsaved@example.org');
    await page.evaluate(() => { window.__accountFake.state.user.actor = 'fresh-alice'; window.__accountFake.state.hold = 'POST /indexing'; });
    await indexingSwitch(page).click();
    await dialog(page, 'Turn indexing off?').waitFor();
    assert.equal(posts(calls, '/indexing'), 0, 'opening the confirmation does not write');
    await button(page, 'Turn indexing off').click();
    await page.waitForFunction(() => window.__accountFake.state.pending.length === 1);
    assert.equal(await button(page, 'Turn indexing off').isDisabled(), true);
    assert.equal(await button(page, 'Cancel').isDisabled(), true);
    const heldSwitch = page.locator('[data-view="profile"] label.switch input');
    assert.equal(await heldSwitch.isChecked(), true, 'the old state is shown while POST is in flight');
    await page.evaluate(() => { const state = window.__accountFake.state; state.release(); state.hold = 'GET /indexing'; });
    await page.waitForFunction(() => window.__accountFake.state.pending.some(entry => entry.call.method === 'GET' && entry.call.path === '/indexing'));
    assert.equal(await heldSwitch.isChecked(), true, 'a POST acknowledgment alone does not change the state');
    await page.evaluate(() => { location.hash = '#account/tokens'; });
    await page.getByText(HOLD_PREFIX, { exact: false }).waitFor();
    assert.equal(await page.evaluate(() => location.hash), '#account/profile');
    await page.evaluate(() => window.__accountFake.state.release());
    await indexingCard(page).getByText('Off', { exact: true }).waitFor();
    assert.equal(await indexingSwitch(page).count(), 0, 'opting back in is disallowed');
    assert.equal(await page.getByLabel('E-mail', { exact: true }).inputValue(), 'unsaved@example.org', 'the indexing read does not replace the Profile form');
    await button(page, 'Use server default…').click();
    await dialog(page, 'Use the server default?').getByRole('button', { name: 'Use server default', exact: true }).click();
    await indexingCard(page).getByText('On', { exact: true }).waitFor();
    assert.equal(await indexingSwitch(page).isChecked(), true);
    assert.equal(await button(page, 'Use server default…').count(), 0);
    assert.deepEqual(indexingPosts(calls, '/indexing'), [[{ choice: 'disabled' }, 'fresh-alice'], [{ choice: 'inherit' }, 'fresh-alice']]);
  });

  await run('Blabber words the indexing preference in its own text; the other applications keep the shared sentences', async ({ page, open }) => {
    const BLABBER = 'Your messages are indexed for search. With indexing off, your messages are not embedded and are not found by search, by anybody. Delivery, the timeline and history are not affected.';
    await open('settings-indexing', '&app=blabber');
    await indexingCard(page).getByText(BLABBER, { exact: true }).waitFor();
    assert.equal(await indexingCard(page).getByText('Uploads, direct access and sharing don’t change.', { exact: false }).count(), 0);
    await indexingSwitch(page).click();
    const confirm = dialog(page, 'Turn indexing off?');
    await confirm.getByText(BLABBER, { exact: true }).waitFor();
    assert.equal(await confirm.getByText('Turning indexing off hides existing content results', { exact: false }).count(), 0);
    await button(page, 'Cancel').click();
    for (const app of ['haystack', 'manure', 'chronicle']) {
      await open('settings-indexing', `&app=${app}`);
      await indexingCard(page).getByText('This controls content search. Uploads, direct access and sharing don’t change. Turning indexing off hides existing content results without deleting the stored index.', { exact: true }).waitFor();
      assert.equal(await indexingCard(page).getByText(BLABBER, { exact: true }).count(), 0, app);
    }
  });

  await run('a late opt-in acknowledgment cannot replace a newer administrator override', async ({ page, calls, open }) => {
    await open('settings-indexing-opt-in', '&app=haystack&theme=dark');
    await indexingCard(page).getByText('Off', { exact: true }).waitFor();
    assert.equal(await indexingSwitch(page).isChecked(), false);
    await page.evaluate(() => { const state = window.__accountFake.state; state.hold = 'POST /indexing'; state.snapshot = true; });
    await indexingSwitch(page).click();
    await dialog(page, 'Turn indexing on?').getByRole('button', { name: 'Turn indexing on', exact: true }).click();
    await page.waitForFunction(() => window.__accountFake.state.indexing.choices.get('alice') === 'enabled');
    await page.evaluate(() => {
      const state = window.__accountFake.state;
      state.indexing.overrides.set('alice', 'disabled'); state.release();
    });
    await indexingCard(page).getByText('An administrator turned indexing off for this account.', { exact: false }).waitFor();
    assert.equal(await indexingCard(page).getByText('Off', { exact: true }).isVisible(), true);
    assert.equal(await indexingSwitch(page).count(), 0);
    assert.equal(await button(page, 'Use server default…').count(), 0, 'a saved opt-in cannot be reset while forced off');
    assert.deepEqual(indexingPosts(calls, '/indexing'), [[{ choice: 'enabled' }, 'actor-alice']]);
  });

  await run('a saved change with a failed indexing refresh reports the error and can be checked without another write', async ({ page, calls, open }) => {
    await open('settings-indexing');
    await indexingSwitch(page).click();
    await page.evaluate(() => { window.__accountFake.state.indexingReadError = true; });
    await button(page, 'Turn indexing off').click();
    await dialog(page, 'Turn indexing off?').getByRole('alert').getByText('The change was saved, but the current indexing state could not be loaded.', { exact: false }).waitFor();
    assert.equal(await page.getByText('Indexing preference saved', { exact: true }).count(), 0);
    await button(page, 'Cancel').click();
    await indexingCard(page).getByText('Indexing settings could not be loaded', { exact: true }).waitFor();
    assert.equal(await indexingSwitch(page).count(), 0);
    await page.evaluate(() => { window.__accountFake.state.indexingReadError = false; });
    await indexingCard(page).getByRole('button', { name: 'Retry', exact: true }).click();
    await indexingCard(page).getByText('Off', { exact: true }).waitFor();
    assert.equal(posts(calls, '/indexing'), 1);
  });

  await run('Users overrides include own/configured/agent/disabled rows, not pending, and clearing restores the saved choice', async ({ page, calls, open }) => {
    await open('users-indexing');
    await button(page, 'Actions for dmitri').waitFor();
    for (const user of ['alice', 'dmitri', 'collector-bot', 'erin']) {
      const prompt = await overrideDialog(page, user);
      await prompt.getByRole('combobox', { name: 'Override' }).waitFor();
      assert.equal(await prompt.getByRole('combobox', { name: 'Override' }).inputValue(), 'inherit');
      await prompt.getByRole('button', { name: 'Cancel', exact: true }).click();
    }
    assert.equal(await button(page, 'Actions for bob').count(), 0);
    assert.equal(await button(page, 'Approve bob…').isVisible(), true, 'existing pending approval is unchanged');
    assert.equal(await button(page, 'Enable heidi').isVisible(), true, 'existing lifecycle action is unchanged');
    const prompt = await overrideDialog(page, 'heidi');
    const select = prompt.getByRole('combobox', { name: 'Override' });
    const password = prompt.getByLabel('Your current password', { exact: true });
    await prompt.getByText('Currently off. Server default: on.', { exact: true }).waitFor();
    await select.selectOption({ label: 'Force on' });
    await password.fill('incorrect password');
    await button(page, 'Save override').click();
    await prompt.getByRole('alert').getByText('Your password was not accepted.').waitFor();
    assert.equal(await select.inputValue(), 'enabled', 'only proof input is cleared');
    assert.equal(await password.inputValue(), '');
    assert.equal(await page.evaluate(() => document.activeElement.name), 'currentPassword');
    await password.fill(FAKE_PASSWORD);
    await button(page, 'Save override').click();
    await prompt.waitFor({ state: 'detached' });
    await overrideDialog(page, 'heidi');
    assert.equal(await select.inputValue(), 'enabled');
    await prompt.getByText('Currently on. Server default: on.', { exact: true }).waitFor();
    await select.selectOption({ label: 'No override' });
    await password.fill(FAKE_PASSWORD);
    await button(page, 'Save override').click();
    await prompt.waitFor({ state: 'detached' });
    await overrideDialog(page, 'heidi');
    assert.equal(await select.inputValue(), 'inherit');
    await prompt.getByText('Currently off. Server default: on.', { exact: true }).waitFor();
    assert.deepEqual(indexingPosts(calls, '/admin/indexing'), [
      [{ userId: 'heidi', override: 'enabled', currentPassword: 'incorrect password' }, 'actor-alice'],
      [{ userId: 'heidi', override: 'enabled', currentPassword: FAKE_PASSWORD }, 'actor-alice'],
      [{ userId: 'heidi', override: 'inherit', currentPassword: FAKE_PASSWORD }, 'actor-alice']
    ]);
    assert.equal((await storageText(page)).includes(FAKE_PASSWORD), false);
  });

  await run('declarative-only servers expose Profile and just indexing administration, even on a direct Users route', async ({ page, calls, open }) => {
    await open('users-indexing-declarative', '&app=manure');
    await button(page, 'Actions for dmitri').waitFor();
    const sections = page.getByRole('navigation', { name: 'Account sections' }).getByRole('link');
    assert.deepEqual(await sections.evaluateAll(links => links.map(link => link.dataset.section)), ['profile', 'tokens', 'users']);
    assert.deepEqual(await page.getByRole('columnheader').allTextContents(), ['User', 'Indexing', 'Actions']);
    assert.equal(await button(page, 'Enroll user').count(), 0);
    assert.equal(await button(page, 'Approve bob…').count(), 0);
    await button(page, 'Actions for collector-bot').click();
    assert.deepEqual(await page.getByRole('menuitem').allTextContents(), ['Indexing…']);
    await page.getByRole('menuitem', { name: 'Indexing…' }).click();
    const prompt = dialog(page, 'Indexing for “collector-bot”');
    await prompt.getByRole('combobox', { name: 'Override' }).selectOption({ label: 'Force off' });
    await prompt.getByLabel('Your current password').fill(FAKE_PASSWORD);
    await button(page, 'Save override').click();
    await prompt.waitFor({ state: 'detached' });
    await page.locator('tr[data-row-id="collector-bot"]').getByText('Off', { exact: true }).waitFor();
    await page.getByRole('link', { name: 'Profile', exact: true }).click();
    await indexingSwitch(page).waitFor();
    assert.equal(await page.getByLabel('Username', { exact: true }).inputValue(), 'alice');
    assert.equal(await page.getByLabel('E-mail', { exact: true }).count(), 0);
    await page.evaluate(() => { window.__accountFake.state.indexing.admin = false; document.dispatchEvent(new Event('account:invalidate')); });
    await page.getByRole('link', { name: 'Users', exact: true }).waitFor({ state: 'detached' });
    assert.equal(await indexingSwitch(page).isVisible(), true, 'ordinary users can still control their own indexing');
    assert.equal(callsTo(calls, '/admin/users').length + callsTo(calls, '/admin/enrollments').length, 0, 'the old admin plane stays unused');
    assert.deepEqual(indexingPosts(calls, '/admin/indexing'), [[{ userId: 'collector-bot', override: 'disabled', currentPassword: FAKE_PASSWORD }, 'actor-alice']]);
  });

  await run('old APIs retain their account surfaces without exposing indexing', async ({ page, calls, open }) => {
    await open('users-default');
    await button(page, 'Actions for erin').click();
    assert.equal(await page.getByRole('menuitem', { name: 'Indexing…', exact: true }).count(), 0, 'the older Users plane remains available without indexing');
    assert.equal(await page.getByRole('menuitem', { name: 'Reset credentials…', exact: true }).isVisible(), true);
    await open('login-legacy');
    assert.equal(await page.getByRole('link', { name: 'Forgot password?' }).count(), 0);
    assert.equal(await page.getByRole('link', { name: 'Create an account' }).count(), 0);
    await page.getByLabel('Username', { exact: true }).fill('alice');
    await page.getByLabel('Password', { exact: true }).fill(FAKE_PASSWORD);
    const reloaded = page.waitForEvent('load');
    await button(page, 'Sign in').click();
    await reloaded;
    assert.deepEqual(callsTo(calls, '/login').map(call => call.body), [{ login: 'alice', password: FAKE_PASSWORD }]);
    await page.goto(`${server.origin}/?scenario=settings-legacy&steps=0#account/profile`);
    await page.waitForFunction(() => location.hash === '#account/tokens');
    assert.deepEqual(await page.getByRole('navigation', { name: 'Account sections' }).getByRole('link').evaluateAll(links => links.map(link => link.dataset.section)), ['tokens']);
    await mint(page, 'legacy-cli');
    await page.getByLabel('One-time token secret', { exact: true }).waitFor();
    assert.equal(callsTo(calls, '/admin/indexing').length, 0);
  });

  // README "Interleavings", N × P: the fragment is set, the first profile read's answer is applied, and only then is the
  // hashchange delivered. Window listeners run in registration order (capture or not), so the holding listener is
  // installed before the module's own.
  await run('the profile fallback replaces only the routed fragment, never a navigation still being delivered', async ({ page, open }) => {
    await page.addInitScript(() => {
      let held = 0;
      window.__holdRoutes = false;
      window.__heldRoutes = () => held;
      window.addEventListener('hashchange', event => { if (window.__holdRoutes) { event.stopImmediatePropagation(); held++; } });
      window.__deliverRoutes = () => { window.__holdRoutes = false; for (; held > 0; held--) window.dispatchEvent(new HashChangeEvent('hashchange')); };
    });
    await open('settings-legacy', '#/archive');
    await page.evaluate(() => { window.__accountFake.state.hold = 'GET /profile'; location.hash = '#account/profile'; });
    await page.locator('[data-account-outlet] [data-view="loading"]').waitFor();
    // The account read has been applied: no other answer changes the DOM (whose observer routes too) in between.
    await page.locator('[data-account-outlet] a[data-section="tokens"] .count').waitFor();
    await page.evaluate(() => { window.__holdRoutes = true; location.hash = '#/archive'; window.__accountFake.state.release(); });
    await page.locator('[data-account-outlet] a[data-section="profile"]').waitFor({ state: 'detached' });
    assert.equal(await page.evaluate(() => window.__heldRoutes()), 1, 'the hashchange is still undelivered');
    assert.equal(await page.evaluate(() => location.hash), '#/archive', 'the pending navigation keeps its fragment');
    await page.evaluate(() => window.__deliverRoutes());
    await page.getByRole('heading', { name: 'Host view' }).waitFor();
    assert.equal(await page.locator('[data-account-outlet]').isHidden(), true);
    assert.equal(await page.evaluate(() => location.hash), '#/archive');
  });

  await run('long token list: the document is the only scroller and the list head sticks; markup is app-independent', async ({ page, open }) => {
    await open('settings-tokens-long');
    const scrollers = () => page.evaluate(() => [...document.querySelectorAll('body *')].filter(element => {
      const style = getComputedStyle(element);
      return /(auto|scroll)/.test(style.overflowY) && element.scrollHeight > element.clientHeight + 1 && element.getBoundingClientRect().height > 0;
    }).length);
    assert.equal(await scrollers(), 0);
    assert.equal(await page.evaluate(() => document.scrollingElement.scrollHeight > innerHeight), true);
    await page.evaluate(() => window.scrollTo(0, 1500));
    assert.equal(await page.locator('[data-view="tokens"] .account-list-head').evaluate(node => node.getBoundingClientRect().top), MASTHEAD_PX);
    assert.equal(await page.locator('table[data-list="tokens"] th').first().evaluate(node => node.getBoundingClientRect().top), MASTHEAD_PX + VIEWBAR_PX);
    const profileMarkup = async app => {
      await open('settings-profile', `&app=${app}`);
      return page.locator('[data-account-outlet]').evaluate(node => node.innerHTML.replace(/account-[a-z-]+-\d+/g, 'id'));
    };
    assert.equal(await profileMarkup('manure'), await profileMarkup('chronicle'));
  });

  // Spec §8 item 9 at a phone width: no view scrolls sideways, every text (also user-supplied strings without a break
  // opportunity) is drawn inside the viewport and its clipping boxes, and the list tables keep every cell and row action
  // inside the viewport (no column is dropped and there is no inner scroller, spec §1). Tab follows the reading order.
  // Provider sign-in (docs/drafts/20261226-1330-sso-plan/design.md §10). The scenarios are those of its mock-ups; a returned
  // sign-in is the fragment the callback leaves, given to `open` after the scenario.
  const providerButtons = page => page.locator('form[data-account-login] [data-account-providers] button[data-account-provider]');
  const unfoldControl = page => page.locator('form[data-account-login] .link-button[aria-expanded]');
  const cardAlert = page => page.locator('form[data-account-login] [data-account-login-error]');
  const cardStatus = page => page.locator('form[data-account-login] [data-account-sso-status]');
  const fake = (page, change, value) => page.evaluate(([name, to]) => { window.__accountFake.state[name] = to; }, [change, value]);
  const release = page => page.evaluate(() => window.__accountFake.state.release());
  const cardControls = page => loginCard(page).evaluate(form => [...form.querySelectorAll('input, button')].map(control => control.disabled));
  const passwordFormShown = page => Promise.all(['input[name="login"]', 'input[name="password"]', 'button[type="submit"]'].map(selector => loginCard(page).locator(selector).isVisible()));
  // A returned sign-in is a document load: from the same address a fragment alone would not load the page again.
  const returned = async (page, open, scenario, fragment) => { await page.goto('about:blank'); await open(scenario, fragment); };
  const cardSettled = page => page.locator('form[data-account-login]:not([aria-busy="true"])').waitFor({ state: 'attached' });

  await run('provider sign-in: the card has one button for each provider of the policy, in its order and with its label, and none without providers or with an older server', async ({ page, calls, open }) => {
    await open('signin-providers-password');
    await providerButtons(page).first().waitFor();
    const buttons = await providerButtons(page).evaluateAll(nodes => nodes.map(node => [node.dataset.accountProvider, node.textContent, node.type, node.getAttribute('style'), node.querySelector('img, svg') === null]));
    assert.deepEqual(buttons.map(([name]) => name), FAKE_PROVIDERS.map(provider => provider.name));
    for (const [index, [, text, type, style, textOnly]] of buttons.entries()) {
      assert.ok(text.includes(FAKE_PROVIDERS[index].label), 'a button carries the label of the policy');
      assert.deepEqual([type, style, textOnly], ['button', null, true], 'a button is text and classes: it submits nothing and has no inline style or image');
    }
    assert.deepEqual(await passwordFormShown(page), [true, true, true], 'the password form stays below the buttons');
    assert.equal(await unfoldControl(page).count(), 0);
    assert.equal(calls.filter(call => call.method === 'POST').length, 0, 'showing the buttons sends nothing');
    for (const scenario of ['login-default', 'login-legacy', 'login-signup-off']) {
      await open(scenario, '#account-sso=refused&provider=microsoft');
      await loginCard(page).waitFor();
      await page.waitForFunction(() => window.__accountFake.calls.some(call => call.path === '/policy'));
      assert.deepEqual([await page.locator('[data-account-providers]').count(), await unfoldControl(page).count(), await page.locator('.notice').count()], [0, 0, 0], `${scenario}: neither buttons nor a notice of a returned sign-in`);
      assert.deepEqual(await passwordFormShown(page), [true, true, true], `${scenario}: the form is shown`);
      assert.equal(await page.evaluate(() => window.location.hash), '', `${scenario}: the fragment is removed all the same`);
    }
  });

  await run('provider sign-in: a folded password form is behind its control and stays shown once unfolded or used; a sign-in in flight and a refusal keep it shown', async ({ page, calls, open }) => {
    const visibleLinks = () => loginCard(page).locator('a').evaluateAll(links => links.filter(link => link.checkVisibility()).map(link => link.getAttribute('href')));
    await open('signin-providers-only');
    await providerButtons(page).first().waitFor();
    assert.deepEqual([await passwordFormShown(page), await visibleLinks()], [[false, false, false], []], 'folded: neither the form nor its links to recovery and sign-up');
    await unfoldControl(page).click();
    assert.deepEqual([await passwordFormShown(page), await visibleLinks()], [[true, true, true], ['#account/recover', '#account/signup']], 'unfolded: the form with all it has today');
    assert.deepEqual([await unfoldControl(page).count(), await providerButtons(page).count(), await page.evaluate(() => document.activeElement.name)], [0, FAKE_PROVIDERS.length, 'login'], 'the control is gone, the buttons stay, the focus is in the form');
    // For the rest of the page view: another signed-out view and back.
    await page.evaluate(() => { window.location.hash = '#account/signup'; });
    await page.locator('[data-view="signup"]').waitFor();
    await page.evaluate(() => { window.location.hash = ''; });
    await providerButtons(page).first().waitFor();
    assert.deepEqual([await passwordFormShown(page), await unfoldControl(page).count()], [[true, true, true], 0], 'the form stays unfolded on a new card of the page view');

    // The policy answers while a password sign-in is in flight: the form stays, and the buttons that appear are disabled with it.
    await open('signin-providers-only-policy-held');
    await loginCard(page).getByLabel('Username', { exact: true }).fill('alice');
    await loginCard(page).getByLabel('Password', { exact: true }).fill('not the password');
    await fake(page, 'hold', 'POST /login');
    await button(page, 'Sign in').click();
    await page.locator('form[data-account-login][aria-busy="true"]').waitFor();
    await release(page); // the policy; the sign-in is still held
    await providerButtons(page).first().waitFor();
    assert.deepEqual([await passwordFormShown(page), await unfoldControl(page).count()], [[true, true, true], 0], 'in flight: the form is not folded away');
    assert.ok((await cardControls(page)).every(disabled => disabled), 'in flight: the buttons that appeared are disabled with the card');
    await providerButtons(page).first().evaluate(node => node.click());
    assert.equal(calls.filter(call => call.path.startsWith('/sso/')).length, 0, 'a click on a provider while the sign-in is in flight sends nothing');
    await release(page);
    await cardSettled(page);
    await cardAlert(page).locator('.notice').waitFor();
    assert.deepEqual([await passwordFormShown(page), await unfoldControl(page).count()], [[true, true, true], 0], 'refused: the form is shown');
    assert.ok((await cardControls(page)).every(disabled => !disabled), 'the card is usable again, the provider buttons too');
  });

  await run('provider sign-in: a click sends one start with the page\'s path, disables the card and follows an https address; another address is not followed', async ({ page, calls, open }) => {
    const provider = FAKE_PROVIDERS[1], startPath = `/sso/${provider.name}/start`;
    await open('signin-providers-password');
    await page.route('https://login.example.org/**', route => route.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>provider</title>' }));
    await fake(page, 'hold', `POST ${startPath}`);
    await providerButtons(page).nth(1).click();
    await page.locator('form[data-account-login][aria-busy="true"]').waitFor();
    assert.ok((await cardControls(page)).every(disabled => disabled), 'the card is disabled while the start is in flight');
    // A second click, a click on the other provider and a submit of the form send nothing.
    await page.evaluate(() => { for (const node of document.querySelectorAll('[data-account-provider]')) node.click(); document.querySelector('form[data-account-login]').requestSubmit(); });
    // What the card is when the page is left: kept by the test's own listener in the tab's session storage and read after Back.
    await page.evaluate(() => window.addEventListener('pagehide', () => {
      const form = document.querySelector('form[data-account-login]');
      sessionStorage.setItem('card-at-pagehide', JSON.stringify({ busy: form.getAttribute('aria-busy'), disabled: [...form.querySelectorAll('input, button')].every(control => control.disabled) }));
    }));
    await release(page);
    await page.waitForURL(FAKE_PROVIDER_LOCATION);
    assert.equal(await page.title(), 'provider', 'the browser is sent to the address of the answer');
    assert.deepEqual(calls.filter(call => call.method === 'POST').map(call => [call.path, call.body, call.actor]), [[startPath, { returnTo: '/?scenario=signin-providers-password&steps=0' }, null]], 'one start, with the path and query of the page');
    await page.goBack();
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
    assert.deepEqual(JSON.parse(await page.evaluate(() => sessionStorage.getItem('card-at-pagehide'))), { busy: 'true', disabled: true }, 'the card stays disabled until the page unloads');

    // Addresses that are neither https nor of the page's own origin: nothing is followed, the card says so and is usable.
    const navigations = [];
    page.on('request', made => { if (made.isNavigationRequest() && !made.url().startsWith(server.origin)) navigations.push(made.url()); });
    for (const location of ['javascript:window.__followed = true', 'http://login.example.org/authorize', 'data:text/html,<script>parent.__followed = true</script>']) {
      await open('signin-providers-password');
      await fake(page, 'startLocation', location);
      await providerButtons(page).nth(1).click();
      await cardAlert(page).locator('.notice').waitFor();
      assert.deepEqual([navigations, await page.evaluate(() => [window.__followed, window.location.search])], [[], [undefined, '?scenario=signin-providers-password&steps=0']], `${location} is not followed`);
      assert.ok((await cardControls(page)).every(disabled => !disabled), `${location}: the card is usable again`);
    }
  });

  await run('provider sign-in: a refused start shows a state and leaves the card usable; a provider that is gone leaves the card after the policy was read again', async ({ page, calls, open }) => {
    const texts = [];
    for (const refusal of ['rate-limited', 'unavailable']) {
      await open('signin-providers-password');
      await fake(page, 'start', refusal);
      await providerButtons(page).first().click();
      await cardAlert(page).locator('.notice').waitFor();
      texts.push(await cardAlert(page).textContent());
      assert.deepEqual([await providerButtons(page).count(), (await cardControls(page)).every(disabled => !disabled), await page.evaluate(() => document.activeElement.dataset.accountProvider)],
        [FAKE_PROVIDERS.length, true, FAKE_PROVIDERS[0].name], `${refusal}: the card is usable, the focus is back on the button`);
    }
    assert.match(texts[0], /\b14\b/, 'a pause names the wait the server gave (840 s, in minutes)');
    assert.notEqual(texts[0], texts[1]);

    await open('signin-providers-password');
    await fake(page, 'start', 'gone');
    const policyReads = callsTo(calls, '/policy').length;
    await providerButtons(page).first().click();
    await cardAlert(page).locator('.notice').waitFor();
    assert.equal(callsTo(calls, '/policy').length, policyReads + 1, 'the policy is read again');
    assert.deepEqual(await providerButtons(page).evaluateAll(nodes => nodes.map(node => [node.dataset.accountProvider, node.disabled])), [[FAKE_PROVIDERS[1].name, false]], 'the provider that was switched off has no button any more');

    // The last provider gone from a folded card: the card is the one without providers, with its form.
    await open('signin-one-provider');
    await page.evaluate(() => { const state = window.__accountFake.state; state.policy.passwordForm = 'folded'; state.start = 'gone'; });
    await providerButtons(page).first().click();
    await cardAlert(page).locator('.notice').waitFor();
    assert.deepEqual([await page.locator('[data-account-providers]').count(), await unfoldControl(page).count(), await passwordFormShown(page)], [0, 0, [true, true, true]]);
  });

  await run('provider sign-in: each returned outcome selects its own notice, a failure as an alert and the others as a status; the fragment leaves the address and names nothing by itself', async ({ page, open }) => {
    const shown = async () => {
      await providerButtons(page).first().waitFor();
      return { alert: await cardAlert(page).locator('.notice').evaluateAll(nodes => nodes.map(node => node.textContent)), status: await cardStatus(page).locator('.notice').evaluateAll(nodes => nodes.map(node => node.textContent)),
        address: await page.evaluate(() => window.location.href), usable: (await cardControls(page)).every(disabled => !disabled) };
    };
    const texts = new Map();
    for (const [word, slot] of [['refused', 'alert'], ['failed', 'alert'], ['rate-limited', 'alert'], ['unavailable', 'alert'], ['cancelled', 'status'], ['ok', 'alert']]) {
      await returned(page, open, 'signin-providers-password', `#account-sso=${word}&provider=github&user=bob-stone`);
      const state = await shown();
      assert.deepEqual([state.alert.length, state.status.length], slot === 'alert' ? [1, 0] : [0, 1], `${word}: one notice, as ${slot}`);
      assert.deepEqual([state.address.includes('#'), state.address.includes('account-sso'), state.usable], [false, false, true], `${word}: the fragment is gone and the card is usable`);
      texts.set(word, state[slot][0]);
    }
    assert.equal(new Set(['refused', 'failed', 'rate-limited', 'unavailable', 'cancelled'].map(word => texts.get(word))).size, 5, 'refused, failed, rate-limited, unavailable and cancelled each have a notice of their own');
    for (const word of ['refused', 'failed', 'cancelled']) assert.ok(texts.get(word).includes('GitHub'), `${word}: the provider is named by the label of the policy`);

    // Anything that is no outcome is `failed`; a provider the policy does not list and markup are never shown.
    for (const fragment of ['admitted&provider=github', 'failed&provider=Evil%20Corp', 'failed&provider=<img src=x onerror=window.__followed=1>', 'pending&provider=github&user=<b>bob</b>', 'pending&provider=Evil&user=bob-stone', 'pending&user=bob-stone']) {
      await returned(page, open, 'signin-providers-password', `#account-sso=${fragment}`);
      const state = await shown();
      assert.deepEqual([state.alert.length, state.status.length, await page.locator('[data-view="sso-pending"]').count()], [1, 0, 0], `${fragment}: the notice of a failed sign-in`);
      assert.deepEqual(await page.evaluate(() => { const view = document.querySelector('[data-account-auth]'); return [view.textContent.includes('Evil'), view.textContent.includes('<'), view.querySelector('img, b') === null, window.__followed]; }),
        [false, false, true, undefined], `${fragment}: nothing of the fragment is on the page`);
      assert.equal(state.alert[0].includes('GitHub'), fragment.includes('provider=github'), `${fragment}: a provider is named only when the policy lists it`);
    }

    // Shown once: another view of the page and back, and a reload, show the plain card.
    await returned(page, open, 'refused', '');
    assert.equal((await shown()).alert.length, 1);
    await page.evaluate(() => { window.location.hash = '#account/signup'; });
    await page.locator('[data-view="signup"]').waitFor();
    await page.evaluate(() => { window.location.hash = ''; });
    let state = await shown();
    assert.deepEqual([state.alert.length, state.status.length], [0, 0], 'a new card of the page view has no notice');
    await returned(page, open, 'signin-providers-password', '#account-sso=refused&provider=microsoft');
    assert.equal((await shown()).alert.length, 1);
    await page.reload();
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
    state = await shown();
    assert.deepEqual([state.alert.length, state.status.length], [0, 0], 'a reload shows the plain card');
    // A start replaces the notice of the returned sign-in by its own state.
    await returned(page, open, 'refused', '');
    const before = (await shown()).alert[0];
    await fake(page, 'start', 'unavailable');
    await providerButtons(page).first().click();
    await page.waitForFunction(() => window.__accountFake.calls.some(call => call.path.startsWith('/sso/')));
    await cardSettled(page);
    state = await shown();
    assert.deepEqual([state.alert.length, state.alert[0] === before], [1, false], 'one notice: that of the start');
  });

  await run('provider sign-in: a sign-in that waits replaces the card by the waiting card, which names the provider\'s label and the username; a signed-in view gets a toast, and none for ok', async ({ page, calls, open }) => {
    await open('waiting');
    const waiting = page.locator('[data-view="sso-pending"]');
    await waiting.waitFor();
    assert.deepEqual([await loginCard(page).count(), await page.evaluate(() => window.location.hash)], [0, ''], 'the card is replaced and the fragment is gone');
    const text = await waiting.textContent();
    assert.deepEqual([text.includes('Microsoft'), text.includes('bob-stone'), text.includes('microsoft'), text.includes('@')], [true, true, false, false], 'the label and the username, neither the name in configuration nor an address');
    assert.equal(calls.filter(call => call.method === 'POST').length, 0);
    // The policy decides what is shown: until it answers there is neither the card nor the waiting card.
    await page.goto(`${server.origin}/?scenario=signin-providers-only-policy-held&steps=0#account-sso=pending&provider=microsoft&user=bob-stone`);
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
    assert.deepEqual([await loginCard(page).count(), await waiting.count(), await page.evaluate(() => window.location.hash)], [0, 0, '']);
    await release(page);
    await waiting.waitFor();
    // The way back to the card.
    await waiting.getByRole('button').click();
    await providerButtons(page).first().waitFor();
    assert.deepEqual([await waiting.count(), await page.locator('.notice').count()], [0, 0], 'the card, without a notice');

    for (const word of ['refused', 'pending', 'cancelled', 'failed', 'rate-limited', 'unavailable']) {
      await returned(page, open, 'profile', `#account-sso=${word}&provider=microsoft&user=bob-stone`);
      const toast = page.locator('[data-account-toasts] .toast');
      await toast.waitFor();
      assert.deepEqual([await toast.count(), await page.locator('[data-host-main]').isVisible(), await page.evaluate(() => window.location.hash), await page.locator('[data-account-outlet]').isHidden()], [1, true, '', true],
        `${word}: a toast on the host's view, and nothing else changes`);
    }
    await returned(page, open, 'profile', '#account-sso=ok&provider=microsoft&user=carol-diaz');
    assert.equal(await page.evaluate(() => window.location.hash), '');
    await page.evaluate(() => { window.location.hash = '#account/profile'; });
    await page.locator('[data-list="identities"]').waitFor();
    assert.equal(await page.locator('[data-account-toasts] .toast').count(), 0, 'ok: nothing is shown on a signed-in view');
  });

  await run('provider sign-in: the profile of an account without credentials of its own lists its identities and offers neither Password nor Two-factor', async ({ page, calls, open }) => {
    await open('profile');
    const row = page.locator('table[data-list="identities"] tbody tr');
    await row.first().waitFor();
    assert.deepEqual(await page.locator('.account-nav a').evaluateAll(links => links.map(link => link.dataset.section)), ['profile', 'tokens']);
    const rows = await row.evaluateAll(nodes => nodes.map(node => [...node.cells].map(cell => cell.textContent)));
    assert.deepEqual(rows.map(([provider, reported]) => [provider, reported.includes('Carol Diaz'), reported.includes('carol.diaz@example.org')]), [['Microsoft', true, true]], 'the label, and the name and login the provider reported');
    assert.equal(await row.first().locator('time').count(), 1, 'the time of the last check');
    // The e-mail stays editable.
    await page.locator('[data-view="profile"] input[name="email"]').fill('carol@example.org');
    await page.locator('[data-view="profile"] button[type="submit"]').click();
    await page.waitForFunction(() => window.__accountFake.calls.some(call => call.path === '/profile/email'));
    assert.deepEqual(callsTo(calls, '/profile/email').map(call => call.body), [{ email: 'carol@example.org' }]);
    assert.equal(callsTo(calls, '/admin/sign-in').length, 0, 'an account that manages no users does not ask for the sign-in methods');
    // An account without identities has no such list.
    await open('settings-profile', '#account/profile');
    await page.locator('[data-view="profile"] input[name="email"]').waitFor();
    assert.equal(await page.locator('[data-list="identities"]').count(), 0);
  });

  await run('provider sign-in: Users shows identity, last check and standing; a waiting sign-in is approved from its application, which gives the declaration to copy; no reset without credentials', async ({ page, calls, open }) => {
    await open('users');
    const row = id => page.locator(`table[data-list="users"] tr[data-row-id="${id}"]`);
    const cells = id => row(id).evaluate(node => [...node.cells].map(cell => cell.textContent));
    const menu = id => row(id).locator('button[aria-haspopup="menu"]');
    const items = async id => { await menu(id).click(); const count = await row(id).locator('[role="menuitem"]').count(); await page.keyboard.press('Escape'); return count; };
    await row('grace-lin').waitFor();
    const IDS = ['bob-stone', 'carol-diaz', 'dmitri', 'erin-west', 'grace-lin', 'olivia'];
    const [bob, carol, dmitri, erin, grace] = await Promise.all(IDS.map(cells));
    assert.deepEqual([bob[0].includes('Microsoft'), bob[0].includes('bob.stone@example.org'), erin[0].includes('GitHub'), erin[0].includes('erin-west'), dmitri[0].includes('Microsoft'), dmitri[0].includes('dmitri.k@example.org')], Array(6).fill(true),
      'a row names the provider by its label and what it reported; a declared user\'s identity too');
    assert.deepEqual(await Promise.all(IDS.map(id => row(id).locator('td:nth-child(2) time').count())), [1, 1, 1, 1, 1, 0], 'the last check, for the accounts that have an identity');
    assert.deepEqual([carol[2].includes('acme-staff'), grace[2].includes('ex-contractor'), erin[2].includes('alice'), erin[2].includes('contractors')], [true, true, true, true], 'the rule that decided, and who approved');
    const standing = id => row(id).locator('td:nth-child(2) .chip').first().textContent();
    assert.equal(new Set([await standing('bob-stone'), await standing('carol-diaz'), await standing('grace-lin')]).size, 3, 'waiting, admitted and no longer admitted read differently');
    assert.equal(await page.locator('[data-view="users"] .notice-warn').count(), 2, 'the applications and the account that is no longer admitted are announced');
    assert.equal(await items('olivia'), await items('carol-diaz') + 1, 'an account without credentials of its own has no credential reset in its menu');

    // An account in use that the rules send to review at its next sign-in: it waits too, without being an application.
    // And a declared user with a second identity, which has not signed in yet: nothing was reported, so its subject is shown.
    await page.evaluate(() => {
      const users = window.__accountFake.state.users, erin = users.find(user => user.id === 'erin-west');
      erin.standing = 'waiting'; erin.approvedBy = null;
      users.find(user => user.id === 'dmitri').identities.push({ provider: 'github', scope: 'github.com', subject: '7654321', login: null, name: null, email: null, checkedAt: null, outcome: null, rule: null, declaration: { provider: 'github', subject: '7654321' } });
    });
    await row('bob-stone').locator('.col-actions button').click();
    const application = page.locator('dialog[open]');
    const fragment = application.locator('[data-account-identity-fragment]');
    assert.deepEqual(JSON.parse(await fragment.textContent()), { provider: 'microsoft', subject: '00000000-0000-4000-8000-000000000b0b' }, 'the JSON object for the declared user\'s identities');
    await fragment.locator('xpath=..').getByRole('button').click();
    assert.deepEqual(JSON.parse(await page.evaluate(() => navigator.clipboard.readText())), { provider: 'microsoft', subject: '00000000-0000-4000-8000-000000000b0b' }, 'Copy gives the same object');
    assert.equal(await application.locator('.dialog-foot .btn-danger-quiet').count(), 1, 'an application can be rejected');
    await application.locator('button[type="submit"]').click();
    await application.waitFor({ state: 'detached' });
    assert.deepEqual(calls.filter(call => call.method === 'POST').map(call => call.path), ['/admin/users/bob-stone/approve']);
    await menu('bob-stone').waitFor();
    const declared = (await cells('dmitri'))[0];
    assert.deepEqual([declared.indexOf('Microsoft') >= 0, declared.indexOf('GitHub') > declared.indexOf('Microsoft'), declared.includes('7654321'), await row('dmitri').locator('td:nth-child(2) time').count()], [true, true, true, 1],
      'every identity of an account is shown, the one checked last first');

    assert.equal(await page.locator('.account-nav a[data-section="users"] .count').textContent(), '2', 'the waiting account is counted with the application that is left');
    assert.equal(await items('erin-west'), await items('carol-diaz') + 1, 'a waiting account in use has Approve in its menu');
    await menu('erin-west').click();
    await row('erin-west').locator('[role="menuitem"]').first().click();
    assert.deepEqual([JSON.parse(await fragment.textContent()), await application.locator('.dialog-foot .btn-danger-quiet').count()], [{ provider: 'github', subject: '10492455' }, 0], 'its declaration; an account in use is not rejected');
    await application.locator('button[type="submit"]').click();
    await application.waitFor({ state: 'detached' });
    assert.deepEqual(calls.filter(call => call.method === 'POST').map(call => call.path), ['/admin/users/bob-stone/approve', '/admin/users/erin-west/approve']);

    // A sign-up's application is today's: it has no identity to assign.
    await row('frank').locator('.col-actions button').click();
    await application.waitFor();
    assert.equal(await fragment.count(), 0);
  });

  await run('provider sign-in: "Sign-in methods" shows providers, rules and switches as the server gives them and changes nothing; without the route, or for a user, it is not offered', async ({ page, calls, open }) => {
    await open('sign-in-methods');
    const section = page.locator('[data-view="sign-in"]');
    await section.waitFor();
    const methods = await page.evaluate(() => window.__accountFake.state.signIn);
    assert.equal(await page.locator('.account-nav a[data-section="sign-in"]').getAttribute('aria-current'), 'page');
    const blocks = await section.locator('[data-provider]').evaluateAll(nodes => nodes.map(node => ({ name: node.dataset.provider, text: node.textContent, values: [...node.querySelectorAll('dd .mono')].map(value => value.textContent) })));
    assert.deepEqual(blocks.map(block => block.name), methods.providers.map(provider => provider.name), 'the providers in their order, also one that is off');
    for (const [index, provider] of methods.providers.entries()) {
      assert.ok(blocks[index].values.includes(provider.redirect), `${provider.name}: the redirect address, whole`);
      assert.ok([provider.label, provider.kind, ...provider.settings.flatMap(setting => [setting.name, setting.value])].every(value => blocks[index].text.includes(value)), `${provider.name}: label, kind and public settings`);
      await section.locator(`[data-provider="${provider.name}"] button`).click();
      assert.equal(await page.evaluate(() => navigator.clipboard.readText()), provider.redirect, `${provider.name}: Copy gives the redirect address`);
    }
    assert.equal(new Set(await section.locator('[data-provider] > .row .chip').evaluateAll(chips => chips.map(chip => chip.textContent))).size, 2, 'on and off read differently');
    assert.equal(await section.locator('[data-provider] time').count(), methods.providers.filter(provider => provider.keysFetchedAt !== null).length, 'the time the keys were fetched');
    const rules = await section.locator('table[data-list="rules"] tbody tr').evaluateAll(rows => rows.map(node => [node.dataset.rowId, [...node.cells].map(cell => cell.textContent)]));
    assert.deepEqual(rules.slice(0, -1).map(([name]) => name), methods.rules.map(rule => rule.name), 'the rules in their order, then the outcome when none matches');
    for (const [index, rule] of methods.rules.entries()) {
      const [, [, provider, matches]] = rules[index];
      const asked = [...rule.asserted.flatMap(requirement => [requirement.attribute, ...requirement.values]), ...(rule.identity === null ? [] : [rule.identity.subject])];
      assert.ok(provider.includes(rule.provider) && asked.length > 0 && asked.every(value => matches.includes(value)), `${rule.name}: its provider and what it asks for`);
    }
    const outcomes = new Map(rules.map(([name, texts]) => [name, texts[3]]));
    assert.deepEqual([outcomes.get('acme-staff') === outcomes.get('acme-github'), outcomes.get('contractors') === rules.at(-1)[1][3], new Set(['ex-contractor', 'acme-staff', 'contractors'].map(name => outcomes.get(name))).size], [true, true, 3],
      'admit, review and deny read differently; the last row has the outcome of "otherwise"');
    assert.ok((await section.locator('.card-head').first().textContent()).includes(String(methods.sessionDays)), 'the days a provider session lasts');
    assert.deepEqual([await section.locator('input, select, textarea, form, a, [role="menuitem"]').count(), await section.locator('button').count()], [0, methods.providers.length], 'no control but Copy');
    assert.equal(calls.filter(call => call.method === 'POST').length, 0, 'nothing is sent');

    // Provider sign-in not configured: the section has neither providers nor rules, and the switches as they are
    // (sign-up on without approval, invitations off, resets on).
    const switches = () => section.locator('.card').last().locator('.card-body').evaluateAll(rows => rows.map(row => [row.querySelector('p').textContent, row.querySelector('.chip').textContent]));
    const configured = await switches();
    await open('sign-in-methods-off');
    await section.waitFor();
    const plain = await switches();
    assert.deepEqual([await section.locator('[data-provider]').count(), await section.locator('table[data-list="rules"]').count(), await section.locator('button').count()], [0, 0, 0]);
    assert.deepEqual([new Set(configured.map(([, chip]) => chip)).size, plain.map(([, chip]) => chip === configured[0][1])], [1, [true, true, false, true]], 'password sign-in, sign-up, invitations, resets: on or off as the server says');
    assert.notEqual(plain[1][0], configured[1][0], 'sign-up says whether an administrator approves');

    // A server without the route: no entry, and the section's address falls back as any section that is not offered.
    await open('users-default', '#account/sign-in');
    await page.locator('[data-view="profile"]').waitFor();
    assert.deepEqual([callsTo(calls, '/admin/sign-in').length > 0, await page.locator('.account-nav a[data-section="sign-in"]').count(), await page.locator('[data-view="sign-in"]').count(), await page.evaluate(() => window.location.hash)], [true, 0, 0, '#account/profile']);
    assert.equal(await page.locator('[data-account-unverified]').count(), 0, 'a missing route does not question the account');
    // A user who manages nobody.
    await open('profile', '#account/sign-in');
    await page.locator('[data-view="profile"]').waitFor();
    assert.deepEqual([await page.locator('.account-nav a[data-section="sign-in"]').count(), await page.evaluate(() => window.location.hash)], [0, '#account/profile']);
  });

  await run('provider sign-in: the sign-in methods are read before the users, whose read stays the one that decides; a failed read of the methods is repeated with the users\' and then offers the section', async ({ page, calls, open }) => {
    const reads = () => calls.filter(call => call.path === '/admin/sign-in' || call.path === '/admin/users').map(call => call.path);
    // The users' read is the newest read that bears on authority: when it finds the session ended, the account page ends.
    await open('users-read-held');
    await page.waitForFunction(() => window.__accountFake.state.pending.length === 1);
    assert.deepEqual(reads(), ['/admin/sign-in', '/admin/users']);
    await fake(page, 'signedIn', false);
    await release(page);
    await page.locator('[data-view="account-ended"]').waitFor();

    // A read of the methods that fails otherwise than with 404: no section yet, and the account is not questioned.
    await open('sign-in-methods-failing');
    const entry = page.locator('.account-nav a[data-section="sign-in"]');
    await page.locator('table[data-list="users"] tr[data-row-id="grace-lin"]').waitFor();
    assert.deepEqual([reads().slice(2), await entry.count(), await page.locator('[data-account-unverified]').count()], [['/admin/sign-in', '/admin/users'], 0, 0]);
    // Focus re-reads the account; the methods are read again, before the users, and fail again.
    await page.evaluate(() => window.dispatchEvent(new Event('focus')));
    await page.waitForFunction(() => window.__accountFake.calls.filter(call => call.path === '/admin/users').length === 2);
    assert.deepEqual(reads().slice(4), ['/admin/sign-in', '/admin/users']);
    // Once the read answers, the section is offered, without a reload.
    await fake(page, 'signInRead', 'ok');
    await page.evaluate(() => window.dispatchEvent(new Event('focus')));
    await entry.waitFor();
    assert.deepEqual([reads().slice(6), await page.locator('[data-account-unverified]').count()], [['/admin/sign-in', '/admin/users'], 0]);
    await entry.click();
    await page.locator('[data-view="sign-in"] [data-provider]').first().waitFor();
  });

  // The duplicates of declared users (docs/drafts/20261231-0000-assigned-identity-duplicates/design.md §5.2), on the rows of
  // withDuplicates (dev/fake-server.js). A control of a row is told by its `data-account-action`, a mark by its
  // `data-account-mark`. What a case changes in the fake's users reaches the page with the next list it reads.
  const userRow = (page, id) => page.locator(`table[data-list="users"] tr[data-row-id="${id}"]`);
  const rowActions = (page, id) => userRow(page, id).locator('[data-account-action]').evaluateAll(nodes => nodes.map(node => node.dataset.accountAction).sort());
  const rowMarks = (page, id) => userRow(page, id).locator('[data-account-mark]').evaluateAll(nodes => nodes.map(node => node.dataset.accountMark));
  // Opens what a control of the row opens; the control is a button of the row or an item of its menu.
  const rowControl = async (page, id, action) => {
    const control = userRow(page, id).locator(`[data-account-action="${action}"]`);
    if (!await control.isVisible()) await userRow(page, id).locator('button[aria-haspopup="menu"]').click();
    await control.click();
    const opened = page.locator('dialog[open]');
    await opened.waitFor();
    return opened;
  };
  const usersReads = page => page.evaluate(() => window.__accountFake.calls.filter(call => call.method === 'GET' && call.path === '/admin/users').length);
  const usersReadAgain = (page, before, what) => page.waitForFunction(count => window.__accountFake.calls.filter(call => call.method === 'GET' && call.path === '/admin/users').length === count + 1, before)
    .catch(() => assert.fail(`${what}: the list was not read again`));
  const userPosts = calls => calls.filter(call => call.method === 'POST' && call.path.startsWith('/admin/users/')).map(call => [call.path, call.body, call.actor]);

  await run('duplicates: a superseded or stranded row has its mark and neither the enabling nor the approval nor the change of role, whatever its status, and the deletion exactly when the account holds nothing', async ({ page, calls, open }) => {
    await open('users-duplicates');
    await userRow(page, 'dmitri-2').waitFor();
    // As a server lists them once it has reconciled: disabled, the first one kept because it holds something.
    assert.deepEqual([await rowMarks(page, 'dmitri-2'), await userRow(page, 'dmitri-2').locator('.col-actions button').count()], [['superseded'], 0], 'superseded and not deletable: no control at all');
    assert.deepEqual([await rowMarks(page, 'dmitri-k'), await rowActions(page, 'dmitri-k'), await userRow(page, 'dmitri-k').locator('.col-actions button').count()], [['stranded'], ['delete'], 1], 'stranded and deletable: the deletion alone');
    // The rows beside them: a disabled account that holds nothing is enabled or deleted; an application is approved; an account in use has its role changed.
    assert.deepEqual([await rowActions(page, 'erin-west'), await rowActions(page, 'bob-stone'), await rowActions(page, 'carol-diaz')], [['delete', 'enable'], ['approve'], ['admin', 'disable']]);
    assert.deepEqual(await Promise.all(['erin-west', 'bob-stone', 'carol-diaz', 'dmitri'].map(id => rowMarks(page, id))), [[], [], [], []], 'no mark without the member');
    const filters = page.locator('[data-view="users"] .segmented button'), listed = () => page.locator('table[data-list="users"] tbody tr').evaluateAll(rows => rows.map(row => row.dataset.rowId));
    await filters.nth(2).click();
    assert.deepEqual(await listed(), ['dmitri-2', 'dmitri-k', 'erin-west'], 'the disabled filter has the superseded rows that are disabled');
    await filters.first().click();
    assert.equal(await page.locator('.account-nav a[data-section="users"] .count').textContent(), '2');

    // Rows that the server's list has not reached yet have the status they still have, and are superseded all the same.
    await page.evaluate(() => {
      const user = id => window.__accountFake.state.users.find(entry => entry.id === id);
      delete user('dmitri-2').deletable; Object.assign(user('dmitri-2'), { status: 'active', admin: true });
      delete user('nora-3').namesake; user('nora-3').superseded = { by: 'nora' };
    });
    // The deletion: one confirmation of the danger kind, nothing to fill in; it posts to the user's route and the list is read again.
    const removal = await rowControl(page, 'dmitri-k', 'delete');
    assert.deepEqual([await removal.locator('button[type="submit"].btn-danger').count(), await removal.locator('input, select').count()], [1, 0]);
    await removal.locator('button[type="submit"]').click();
    await removal.waitFor({ state: 'detached' });
    await userRow(page, 'dmitri-k').waitFor({ state: 'detached' });
    assert.deepEqual(userPosts(calls), [['/admin/users/dmitri-k/delete', {}, 'actor-alice']]);
    assert.deepEqual([await rowMarks(page, 'dmitri-2'), await rowActions(page, 'dmitri-2')], [['superseded'], ['disable']], 'superseded and still in use: it can be disabled, and nothing else');
    assert.deepEqual([await rowMarks(page, 'nora-3'), await userRow(page, 'nora-3').locator('.col-actions button').count()], [['superseded'], 0], 'a superseded application is not approved');
    assert.equal(await page.locator('.account-nav a[data-section="users"] .count').textContent(), '1', 'nor counted among those that wait for approval');
  });

  await run('duplicates: the approval of an account with a namesake leads with the declaration, cannot be sent before the box is ticked and names the declared user; without a namesake the dialog and the request are those of before', async ({ page, calls, open }) => {
    await open('users-duplicates');
    await userRow(page, 'nora-3').waitFor();
    const application = page.locator('dialog[open]'), submit = application.locator('button[type="submit"]'), box = application.locator('input[type="checkbox"]'), fragment = application.locator('[data-account-identity-fragment]');
    const submitDisabled = () => submit.isDisabled();
    await rowControl(page, 'nora-3', 'approve');
    assert.deepEqual([await box.count(), await submitDisabled()], [1, true], 'the approval waits for the confirmation');
    assert.deepEqual([await box.isChecked(), JSON.parse(await fragment.textContent())], [false, { provider: 'github', subject: '10493001' }]);
    assert.equal(await application.evaluate(node => (node.querySelector('[data-account-identity-fragment]').compareDocumentPosition(node.querySelector('input[type="checkbox"]')) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0), true, 'the declaration comes before the confirmation');
    // A submission that is not a click on the button sends nothing either: Enter on the box, and the form submitted by script.
    await box.press('Enter');
    await application.locator('form').evaluate(form => form.requestSubmit());
    await box.check();
    assert.equal(await submitDisabled(), false);
    await box.uncheck();
    assert.equal(await submitDisabled(), true, 'taking the confirmation back disables the approval again');
    await application.locator('form').evaluate(form => form.requestSubmit());
    assert.deepEqual(userPosts(calls), [], 'nothing was sent without the confirmation');
    // The request states the confirmation as the box has it: a button enabled past the page claims none, and the server refuses it.
    await submit.evaluate(node => { node.disabled = false; });
    await submit.click();
    await application.locator('[role="alert"]:visible').waitFor();
    assert.deepEqual([userPosts(calls), await submitDisabled()], [[['/admin/users/nora-3/approve', {}, 'actor-alice']], true]);
    // An account in use that waits for review is approved the same way.
    await page.evaluate(() => { Object.assign(window.__accountFake.state.users.find(user => user.id === 'nora-2'), { standing: 'waiting' }); });
    await box.check();
    await submit.click();
    await application.waitFor({ state: 'detached' });
    await userRow(page, 'nora-3').locator('button[aria-haspopup="menu"]').waitFor();
    assert.deepEqual(userPosts(calls).slice(1), [['/admin/users/nora-3/approve', { distinctFrom: 'nora' }, 'actor-alice']]);
    assert.deepEqual([await rowMarks(page, 'nora-3'), await rowMarks(page, 'nora-2')], [['namesake'], ['namesake']], 'the rows are marked, the approved one too');
    assert.equal((await rowActions(page, 'nora-2')).includes('link'), false, 'an account that waits has the declaration in its approval');
    await rowControl(page, 'nora-2', 'approve');
    assert.deepEqual([await box.count(), await submitDisabled(), JSON.parse(await fragment.textContent())], [1, true, { provider: 'microsoft', subject: '00000000-0000-4000-8000-0000000000a2' }]);
    await box.check();
    await submit.click();
    await application.waitFor({ state: 'detached' });
    await userRow(page, 'nora-2').locator('[data-account-action="link"]').waitFor({ state: 'attached' });
    assert.deepEqual(userPosts(calls).slice(2), [['/admin/users/nora-2/approve', { distinctFrom: 'nora' }, 'actor-alice']]);

    // An account in use with a namesake: its menu gives the same declaration, and sends nothing.
    const link = await rowControl(page, 'nora-2', 'link');
    assert.deepEqual([JSON.parse(await fragment.textContent()), await link.locator('button[type="submit"]').count(), await box.count()], [{ provider: 'microsoft', subject: '00000000-0000-4000-8000-0000000000a2' }, 0, 0]);
    await page.keyboard.press('Escape');
    await link.waitFor({ state: 'detached' });

    // Without a namesake: no box, the approval is enabled, and its body is empty.
    await rowControl(page, 'bob-stone', 'approve');
    assert.deepEqual([await box.count(), await submitDisabled()], [0, false]);
    await submit.click();
    await application.waitFor({ state: 'detached' });
    assert.deepEqual(userPosts(calls).slice(3), [['/admin/users/bob-stone/approve', {}, 'actor-alice']]);
  });

  await run('duplicates: a refused approval, enabling or deletion keeps its dialog with the refusal and reads the list again', async ({ page, calls, open }) => {
    await open('users-duplicates');
    await userRow(page, 'nora-3').waitFor();
    // Each time the server has moved on since the page read its list: `change` is what happened there.
    const refused = async (id, action, change) => {
      const reads = await usersReads(page);
      await page.evaluate(([name, members]) => { Object.assign(window.__accountFake.state.users.find(user => user.id === name), members); }, [id, change]);
      const opened = await rowControl(page, id, action), box = opened.locator('input[type="checkbox"]');
      if (await box.count() > 0) await box.check();
      await opened.locator('button[type="submit"]').click();
      await opened.locator('[role="alert"]:visible').waitFor();
      await usersReadAgain(page, reads, `${action} of ${id}`);
      assert.equal(await opened.isVisible(), true, `${action} of ${id}: the dialog stays with the refusal`);
      await page.keyboard.press('Escape');
      await opened.waitFor({ state: 'detached' });
    };
    // The identity of a disabled account was assigned: enabling is forbidden. The row then is the one of the list read again.
    await refused('erin-west', 'enable', { superseded: { by: 'dmitri' } });
    await userRow(page, 'erin-west').locator('[data-account-mark="superseded"]').waitFor();
    assert.deepEqual(await rowActions(page, 'erin-west'), ['delete']);
    // The identity of an application was assigned: the server removes the application and answers that it is gone.
    await refused('nora-3', 'approve', { superseded: { by: 'nora' } });
    await userRow(page, 'nora-3').waitFor({ state: 'detached' });
    // A declared user of that name appeared: an approval without the confirmation is invalid.
    await refused('bob-stone', 'approve', { namesake: 'nora' });
    await userRow(page, 'bob-stone').locator('[data-account-mark="namesake"]').waitFor();
    // The account came to hold something: its deletion is forbidden.
    await refused('dmitri-k', 'delete', { deletable: false });
    await userRow(page, 'dmitri-k').locator('[data-account-action]').waitFor({ state: 'detached' });
    assert.deepEqual(userPosts(calls), [['/admin/users/erin-west/enabled', { enabled: true }, 'actor-alice'], ['/admin/users/nora-3/approve', { distinctFrom: 'nora' }, 'actor-alice'],
      ['/admin/users/bob-stone/approve', {}, 'actor-alice'], ['/admin/users/dmitri-k/delete', {}, 'actor-alice']]);
  });

  await run('390 px: no account view scrolls sideways or clips text; table cells, row actions and dialogs stay within the viewport; Tab follows the reading order', async ({ page, errors }) => {
    const PHONE = { width: 390, height: 844 }, WIDE = { width: 1440, height: 900 };
    // Each scenario is driven into its state by the harness (with ?steps), on its own page: the states with a shown-once
    // value hold navigation away (beforeunload). The last one stays open for the 1440 checks.
    const VIEWS = ['login-default', 'login-locked', 'login-totp', 'login-pending', 'signup-default', 'signup-pending', 'signup-enroll', 'recover-default',
      'settings-profile', 'settings-indexing', 'settings-indexing-managed', 'settings-password', 'settings-totp-replace', 'users-menu', 'users-indexing-override', 'settings-tokens-long-strings', 'users-long-strings',
      'signin-providers-password', 'signin-providers-only', 'waiting', 'refused', 'users', 'users-application', 'sign-in-methods', 'profile',
      'users-duplicates', 'users-duplicates-approve', 'users-duplicates-link', 'users-duplicates-delete',
      'settings-tokens-secret', 'users-enroll-link'];
    const outside = view => view.evaluate(() => {
      const width = document.scrollingElement.clientWidth;
      const out = node => { const box = node.getBoundingClientRect(); return box.width === 0 || box.left < 0 || box.right > width; };
      const cells = [...document.querySelectorAll('table[data-list] tbody tr')].flatMap(row => [...row.cells]
        .filter(cell => !cell.checkVisibility() || out(cell) || cell.scrollWidth > cell.clientWidth).map(cell => `${row.dataset.rowId} cell ${cell.cellIndex}`));
      const actions = [...document.querySelectorAll('table[data-list] tbody button, dialog[open] button')].filter(button => button.closest('[role="menu"]') === null)
        .filter(button => !button.checkVisibility({ opacityProperty: true, visibilityProperty: true }) || out(button)).map(button => button.getAttribute('aria-label') ?? button.textContent);
      const overlays = [...document.querySelectorAll('[role="menu"], dialog[open]')].filter(overlay => overlay.checkVisibility() && out(overlay)).map(overlay => overlay.tagName);
      return [...cells, ...actions, ...overlays];
    });
    // Text of the account surfaces that is drawn outside the viewport or cut by a box that clips its overflow.
    const clippedText = view => view.evaluate(() => {
      const width = document.scrollingElement.clientWidth, cut = [];
      for (const root of document.querySelectorAll('[data-account-outlet]:not([hidden]), [data-account-auth], dialog[open], [data-account-toasts]')) {
        const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
        for (let node = walker.nextNode(); node !== null; node = walker.nextNode()) {
          if (node.textContent.trim() === '' || !node.parentElement.checkVisibility() || node.parentElement.closest('thead, .sr-only') !== null) continue;
          const range = document.createRange(); range.selectNodeContents(node);
          const box = range.getBoundingClientRect();
          let inside = box.left >= 0 && box.right <= width;
          for (let box2 = node.parentElement; inside && box2 !== root.parentElement; box2 = box2.parentElement) {
            if (getComputedStyle(box2).overflowX === 'visible') continue;
            const clip = box2.getBoundingClientRect();
            inside = box.left >= clip.left - 0.5 && box.right <= clip.right + 0.5;
          }
          if (!inside) cut.push(node.textContent.trim().slice(0, 24));
        }
      }
      return cut;
    });
    // The focus stops reached with Tab from the first label, in reading order (a later stop is lower, or on the same line
    // further right).
    const focusOrder = async (view, labels) => {
      await view.getByRole('button', { name: labels[0], exact: true }).focus();
      const stops = [];
      for (const [index] of labels.entries()) {
        if (index > 0) await view.keyboard.press('Tab');
        stops.push(await view.evaluate(() => { const box = document.activeElement.getBoundingClientRect(); return { label: document.activeElement.getAttribute('aria-label'), x: box.left + box.width / 2, y: box.top + box.height / 2, h: box.height }; }));
      }
      assert.deepEqual(stops.map(stop => stop.label), labels);
      for (const [index, stop] of stops.entries()) {
        if (index === 0) continue;
        const before = stops[index - 1], sameLine = Math.abs(stop.y - before.y) < Math.min(stop.h, before.h) / 2;
        assert.ok(sameLine ? stop.x > before.x : stop.y > before.y, `${stop.label} comes after ${before.label} in reading order`);
      }
    };
    const TOKEN_STOPS = ['Copy token ID of devbox-collector', 'Revoke devbox-collector', 'Copy token ID of ci-collector-02'];
    const USER_STOPS = ['Revoke the invitation for carol', 'Actions for erin', 'Actions for grace'];
    let view = null;
    for (const name of VIEWS) {
      if (view !== null) await view.close({ runBeforeUnload: false });
      view = await page.context().newPage();
      view.on('pageerror', error => errors.push(error.message));
      await view.setViewportSize(PHONE);
      await view.goto(`${server.origin}/?scenario=${name}`);
      await view.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
      assert.deepEqual(await view.evaluate(() => [document.scrollingElement.scrollWidth, document.scrollingElement.clientWidth]), [PHONE.width, PHONE.width], `${name}: no sideways scroll`);
      assert.deepEqual(await outside(view), [], `${name}: every cell, row action and dialog is within the viewport`);
      assert.deepEqual(await clippedText(view), [], `${name}: no text is drawn outside the viewport or clipped`);
      if (name === 'login-locked') {
        const [card, submit] = await Promise.all(['form[data-account-login]', 'form[data-account-login] button[type="submit"]'].map(selector => view.locator(selector).evaluate(node => node.getBoundingClientRect().toJSON())));
        assert.equal(await view.locator('form[data-account-login] input[name="totp"]').isVisible(), true, `${name}: the code field is shown`);
        assert.ok(submit.left >= card.left && submit.right <= card.right && submit.top >= card.top && submit.bottom <= card.bottom, `${name}: "Sign in" stays inside the card`);
      }
      if (name === 'sign-in-methods') {
        // The lines an address is drawn on (the tops of its characters): one that fits the card is not broken, which in a
        // narrow column left its last letter on a line of its own.
        const lines = await view.locator('[data-view="sign-in"] dd .mono').evaluateAll(nodes => Object.fromEntries(nodes.map(value => {
          const tops = new Set();
          for (let at = 0; at < value.firstChild.length; at++) { const range = document.createRange(); range.setStart(value.firstChild, at); range.setEnd(value.firstChild, at + 1); tops.add(Math.round(range.getBoundingClientRect().top)); }
          return [value.textContent, tops.size];
        })));
        assert.equal(lines['https://login.accounts.example.org'], 1, `${name}: an address that fits the card is on one line`);
      }
      if (name === 'settings-tokens-long-strings') {
        await view.getByText(`Copy the secret for “${LONG_TOKEN_NAME}” now`).waitFor();
        assert.equal(await view.locator('tr.is-revoked').count(), 1, 'the revoked token is shown');
      }
      if (name === 'users-long-strings') {
        const application = view.getByRole('dialog', { name: `Application of “${longLogin('bob')}”`, exact: true });
        for (const action of ['Approve', 'Reject application…', 'Cancel']) assert.equal(await application.getByRole('button', { name: action, exact: true }).isVisible(), true, action);
      }
      if (name === 'settings-tokens-secret') {
        assert.ok(await view.locator('table[data-list="tokens"] tbody tr').count() >= 2);
        await focusOrder(view, TOKEN_STOPS);
        await view.setViewportSize(WIDE);
        await focusOrder(view, TOKEN_STOPS);
      }
    }
    for (const row of ['bob', 'erin']) assert.equal(await view.locator(`tr[data-row-id="${row}"]`).count(), 1, `${row}: a pending applicant and an ordinary user are listed`);
    await focusOrder(view, USER_STOPS);
    // 1440 keeps the table form: one header row with every column side by side.
    await view.setViewportSize(WIDE);
    const heads = await view.locator('table[data-list="users"] thead th').evaluateAll(cells => cells.map(cell => [cell.getBoundingClientRect().top, cell.getBoundingClientRect().width > 0]));
    assert.equal(heads.length, 6);
    assert.deepEqual(heads, heads.map(() => [heads[0][0], true]));
    await focusOrder(view, USER_STOPS);
    await view.close({ runBeforeUnload: false });
  });

  // UX-JIT (shared/ui-web/tests/layout-quiescence.mjs): with scrollbars that take space, at 100 % and 125 % display scaling,
  // the Users and Tokens tables settle around the window height where the document starts to scroll.
  const LAYOUT_WIDTH = 1440, LAYOUT_LOAD_HEIGHT = 900, LAYOUT_VIEWS = [['users-default', 'Users', 'tr[data-row-id="erin"]'], ['settings-tokens', 'Tokens', 'table[data-list="tokens"] tr[data-row-id]']];
  const layoutBrowsers = await Promise.all(LAYOUT_SCALES.map(scale => launchWithScrollbars(chromium, scale, { executablePath: undefined, args: [] })));
  try {
    const outcomes = await Promise.allSettled(LAYOUT_SCALES.flatMap((scale, index) => LAYOUT_VIEWS.map(async ([scenario, name, ready]) => {
      const context = await layoutContext(layoutBrowsers[index], {}), page = await context.newPage(), errors = [];
      page.on('pageerror', error => errors.push(error.message));
      try {
        await resizeWindow(page, LAYOUT_WIDTH, LAYOUT_LOAD_HEIGHT);
        await page.goto(`${server.origin}/?scenario=${scenario}&steps=0`);
        await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true'); await page.locator(ready).first().waitFor();
        await assertQuiescentAroundThreshold(page, `${name} at ${scale * 100} %`, { width: LAYOUT_WIDTH, scroller: null });
        assert.deepEqual(errors, []);
      } finally { await context.close(); }
    })));
    assert.deepEqual(outcomes.filter(outcome => outcome.status === 'rejected').map(outcome => outcome.reason.message), [], 'Users and Tokens settle at every size');
    cases++; console.log('PASS account views: Users and Tokens settle with space-taking scrollbars at 100 % and 125 % around their scroll threshold');
  } finally { await Promise.all(layoutBrowsers.map(item => item.close())); }

  // Back from the provider into a page that the browser kept in its back/forward cache. Playwright's default arguments and
  // the headless shell switch that cache off, so this case has a browser of its own: the full Chromium in its new headless
  // mode, with the cache left on. The page is not loaded again: the case proves that by a value it left in the page.
  const cachingBrowser = await chromium.launch({ headless: false, args: ['--headless=new'], ignoreDefaultArgs: ['--disable-back-forward-cache'] });
  try {
    const context = await cachingBrowser.newContext({ viewport: { width: 1440, height: 900 } }), page = await context.newPage(), errors = [];
    page.setDefaultTimeout(STEP_TIMEOUT_MS);
    page.on('pageerror', error => errors.push(error.message));
    try {
      const starts = () => page.evaluate(() => window.__accountFake.calls.map(call => `${call.method} ${call.path}`));
      await page.route('https://login.example.org/**', route => route.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>provider</title>' }));
      await page.goto(`${server.origin}/?scenario=signin-providers-password&steps=0`);
      await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
      await page.evaluate(() => { window.__restored = false; window.addEventListener('pageshow', event => { if (event.persisted) window.__restored = true; }); });
      await providerButtons(page).nth(1).click();
      await page.waitForURL(FAKE_PROVIDER_LOCATION);
      await page.evaluate(() => { window.history.back(); });
      await page.waitForFunction(() => window.__restored === true);
      const sent = await starts();
      assert.deepEqual(sent.filter(call => call.startsWith('POST')), [`POST /sso/${FAKE_PROVIDERS[1].name}/start`], 'the page shown again is the one that sent the start: it came from the cache');
      assert.deepEqual([await loginCard(page).getAttribute('aria-busy'), (await cardControls(page)).every(disabled => !disabled), await page.locator('[data-account-auth] .notice').count()], ['false', true, 0],
        'the card is usable again, without a notice');
      // A second click starts again, and the restored page has sent nothing else.
      await fake(page, 'hold', `POST /sso/${FAKE_PROVIDERS[0].name}/start`);
      await providerButtons(page).first().click();
      await page.locator('form[data-account-login][aria-busy="true"]').waitFor();
      assert.deepEqual(await starts(), [...sent, `POST /sso/${FAKE_PROVIDERS[0].name}/start`]);
      assert.deepEqual(errors, []);
      cases++; console.log('PASS account views: provider sign-in: Back from the provider into a page restored from the back/forward cache gives a usable card, and a second click starts again');
    } finally { await context.close(); }
  } finally { await cachingBrowser.close(); }

  console.log(`PASS ${cases} account view browser cases`);
} finally { await browser.close(); await server.close(); }
