// Harness scenarios: one per mockup state of the account surfaces (mockups account-*.html), named
// <surface>-<state> so that captures match the mockup shots (account-<surface>-<state>-<width>.png).
// `fixture(f)` adjusts the fake server, `hash` is the initial fragment, `steps(d)` drives the real views
// into the state through the DOM (skipped with ?steps=0), `ready` is the CSS selector that marks the state.
import { FAKE_ENROLLMENT_CODE, FAKE_PASSWORD, FAKE_TAKEN_USERNAME, FAKE_WRONG_CODE, withDuplicates, withProviderSignIn } from './fake-server.js';

const signedOut = f => { f.signedIn = false; };
const LOGIN = 'form[data-account-login]';
async function signIn(d, login) { await d.fill('Username', login); await d.fill('Password', FAKE_PASSWORD); await d.click('Sign in'); }
async function signupValues(d, username, password, code) {
  await d.fill('Username', username); await d.fill('E-mail', `${username}@example.org`); await d.fill('Password', password);
  await d.fill('Enter the 6-digit code the app shows', code);
}
async function newToken(d, name) { await d.click('New token'); await d.fill('Name', name); }
async function mintToken(d) { await newToken(d, 'laptop-cli'); await d.click('Create token'); await d.wait('[data-account-secret]'); }
async function userMenu(d, item) { await d.wait('tr[data-row-id="erin"]'); await d.click('Actions for erin'); await d.click(item); }

const scenario = (surface, state, spec) => [`${surface}-${state}`, { signedIn: true, hash: '', fixture: () => {}, steps: async () => {}, ...spec }];
const auth = (state, spec) => scenario('login', state, { signedIn: false, ready: LOGIN, ...spec, fixture: f => { signedOut(f); (spec.fixture ?? (() => {}))(f); } });
const signup = (state, spec) => scenario('signup', state, { signedIn: false, hash: '#account/signup', ...spec, fixture: f => { signedOut(f); (spec.fixture ?? (() => {}))(f); } });
const recover = (state, spec) => scenario('recover', state, { signedIn: false, hash: '#account/recover', ready: '[data-view="recover"]', ...spec, fixture: f => { signedOut(f); (spec.fixture ?? (() => {}))(f); } });
const settings = (state, spec) => scenario('settings', state, spec);
const users = (state, spec) => scenario('users', state, { hash: '#account/users', ready: 'tr[data-row-id="erin"]', ...spec });
const TOKENS = '#account/tokens', TOKEN_ROWS = 'table[data-list="tokens"] tr[data-row-id]';
const INDEXING_CARD = '[data-view="profile"] section.card';
const INDEXING_USERS = 'tr[data-row-id="dmitri"] button[aria-haspopup="menu"]';
function withIndexing(f, settings = {}) {
  f.indexing = { defaultEnabled: true, allowOptIn: false, allowOptOut: true, admin: f.profile?.admin === true,
    choices: new Map(), overrides: new Map(), ...settings };
}
// User-supplied strings without a break opportunity: the longest token name the form accepts, logins and e-mails.
export const LONG_TOKEN_NAME = 'W'.repeat(120);
export const longLogin = id => `${id}${'w'.repeat(60)}`;
const longEmail = id => `${longLogin(id)}@${'e'.repeat(40)}.example.org`;
function longStrings(f) {
  for (const user of [f.user, ...f.users]) { user.login = longLogin(user.id); if (user.email !== null) user.email = longEmail(user.id); }
  f.profile.email = longEmail(f.user.id);
  for (const enrollment of f.enrollments) if (enrollment.kind === 'invite') enrollment.username = longLogin(enrollment.username);
  f.tokens[2].name = LONG_TOKEN_NAME;
  f.tokens[6].name = 'R'.repeat(120);
}

// Provider sign-in: one scenario for each state of its mock-ups (docs/drafts/20261226-1330-sso-plan/mockups), named
// like the mock-up. A returned sign-in is the fragment the callback leaves; the profile is that of an account a
// provider sign-in made.
const signInCard = (name, spec) => [name, { signedIn: false, hash: '', steps: async () => {}, ready: '[data-account-providers]', ...spec, fixture: f => { signedOut(f); withProviderSignIn(f); (spec.fixture ?? (() => {}))(f); } }];
const administration = (name, spec) => [name, { signedIn: true, steps: async () => {}, fixture: withProviderSignIn, ...spec }];
// The duplicates of declared users (fake-server.js, withDuplicates): the list, and the dialogs its rows open.
const duplicates = (name, spec) => administration(name, { hash: '#account/users', fixture: withDuplicates, ready: 'dialog[open]', ...spec });
function providerMadeProfile(f) {
  withProviderSignIn(f);
  Object.assign(f.user, { id: 'carol-diaz', login: 'carol-diaz', displayName: 'carol-diaz', actor: 'actor-carol-diaz' });
  Object.assign(f.profile, { admin: false, email: 'carol.diaz@example.org', totp: { required: false, state: 'none' }, manage: { email: true, password: false, totp: false, users: false, enrollment: false, reset: false },
    identities: [{ provider: 'microsoft', label: 'Microsoft', login: 'carol.diaz@example.org', name: 'Carol Diaz', checkedAt: new Date(Date.now() - 6 * 3_600_000).toISOString() }] });
  f.tokens = f.tokens.slice(2, 3);
}

export const SCENARIOS = new Map([
  signInCard('signin-providers-password', {}),
  signInCard('signin-providers-only', { fixture: f => { f.policy.passwordForm = 'folded'; } }),
  signInCard('signin-one-provider', { fixture: f => { f.policy.providers = f.policy.providers.slice(0, 1); } }),
  // The folded card with the policy read held by the fake until a test releases it (pending[0]).
  signInCard('signin-providers-only-policy-held', { ready: LOGIN, fixture: f => { f.policy.passwordForm = 'folded'; f.hold = 'GET /policy'; } }),
  signInCard('waiting', { hash: '#account-sso=pending&provider=microsoft&user=bob-stone', ready: '[data-view="sso-pending"]' }),
  signInCard('refused', { hash: '#account-sso=refused&provider=microsoft', ready: '[data-account-login-error]:not([hidden])' }),
  signInCard('provider-failed', { hash: '#account-sso=failed&provider=microsoft', ready: '[data-account-login-error]:not([hidden])' }),
  administration('users', { hash: '#account/users', ready: 'tr[data-row-id="grace-lin"]' }),
  administration('users-application', { hash: '#account/users', steps: async d => { await d.wait('tr[data-row-id="bob-stone"]'); await d.click('Approve bob-stone…'); }, ready: 'dialog[open]' }),
  administration('sign-in-methods', { hash: '#account/sign-in', ready: '[data-view="sign-in"]' }),
  administration('profile', { hash: '#account/profile', fixture: providerMadeProfile, ready: '[data-list="identities"]' }),
  // The users' read held by the fake until a test releases it (pending[0]); and a read of the sign-in methods that fails.
  administration('users-read-held', { hash: '#account/users', fixture: f => { withProviderSignIn(f); f.hold = 'GET /admin/users'; } }),
  administration('sign-in-methods-failing', { hash: '#account/users', fixture: f => { withProviderSignIn(f); f.signInRead = 'error'; }, ready: 'tr[data-row-id="grace-lin"]' }),
  duplicates('users-duplicates', { ready: 'tr[data-row-id="dmitri-2"]' }),
  duplicates('users-duplicates-approve', { steps: d => d.click('Approve nora-3…') }),
  duplicates('users-duplicates-approve-confirmed', { steps: async d => { await d.click('Approve nora-3…'); await d.click('This is another person than the declared user nora'); }, ready: 'dialog[open] button[type="submit"]:enabled' }),
  duplicates('users-duplicates-link', { steps: async d => { await d.click('Actions for nora-2'); await d.click('Link to nora instead…'); } }),
  duplicates('users-duplicates-delete', { steps: d => d.click('Delete dmitri-k…') }),
  // A server that has the view and no provider sign-in in its configuration.
  administration('sign-in-methods-off', { hash: '#account/sign-in', fixture: f => { f.signIn = { origin: null, sessionDays: null, otherwise: null, passwordForm: null, providers: [], rules: [], switches: { signup: true, approval: false, enrollment: false, reset: true } }; }, ready: '[data-view="sign-in"]' }),
  auth('default', {}),
  auth('error', { fixture: f => { f.login = 'rejected'; }, steps: d => signIn(d, 'alice'), ready: '[data-account-login-error]:not([hidden])' }),
  auth('pending', { fixture: f => { f.login = 'pending'; }, steps: d => signIn(d, 'bob'), ready: '[data-account-login-error]:not([hidden])' }),
  auth('totp', { fixture: f => { f.login = 'totp'; }, steps: d => signIn(d, 'alice'), ready: 'form[data-account-login-totp]' }),
  auth('totp-error', { fixture: f => { f.login = 'totp'; }, steps: async d => { await signIn(d, 'alice'); await d.fill('6-digit code', FAKE_WRONG_CODE); await d.click('Verify and sign in'); }, ready: 'form[data-account-login-totp] [aria-invalid="true"]' }),
  auth('rate-limited', { fixture: f => { f.login = 'rate-limited'; }, steps: d => signIn(d, 'alice'), ready: '[data-account-login-error]:not([hidden])' }),
  // A held password lock: the password alone is refused, and the refusal offers the optional code field.
  auth('locked', { fixture: f => { f.login = 'locked'; }, steps: d => signIn(d, 'alice'), ready: `${LOGIN} input[name="totp"]` }),
  // The same lock with the policy read held by the fake until a test releases it (pending[0]).
  auth('locked-policy-held', { fixture: f => { f.login = 'locked'; f.hold = 'GET /policy'; } }),
  auth('signup-off', { fixture: f => { f.policy.signup = false; }, ready: `${LOGIN} .auth-foot:not([hidden])` }),
  auth('legacy', { fixture: f => { f.policy = null; f.profile = null; } }),
  signup('default', { steps: d => signupValues(d, 'bob', 'hunter2hunter2', '731905'), ready: '[data-view="signup"] [data-account-qr] i' }),
  signup('errors', { steps: async d => { await signupValues(d, FAKE_TAKEN_USERNAME, 'hunter2hunter2', '731905'); await d.click('Create account'); }, ready: '[data-view="signup"] [aria-invalid="true"]' }),
  signup('pending', { steps: async d => { await signupValues(d, 'bob', 'hunter2hunter2', '731905'); await d.click('Create account'); }, ready: '[data-view="signup-pending"]' }),
  signup('closed', { fixture: f => { f.policy.signup = false; }, ready: '[data-view="auth-status"]' }),
  signup('enroll', { hash: `#account-enroll=${FAKE_ENROLLMENT_CODE}`, ready: '[data-view="enrollment"]' }),
  signup('enroll-reset', { hash: `#account-enroll=${FAKE_ENROLLMENT_CODE}`, fixture: f => { f.enrollment = { ...f.enrollment, username: 'bob', kind: 'reset' }; }, ready: '[data-view="enrollment"]' }),
  signup('enroll-invalid', { hash: '#account-enroll=expired-or-used-code', ready: '[data-view="auth-status"]' }),
  recover('default', { steps: async d => { await d.fill('Username', 'alice'); await d.fill('Authenticator code', '204817'); await d.fill('New password', 'a-new-long-password'); } }),
  recover('rejected', { fixture: f => { f.recover = 'rejected'; }, steps: async d => { await d.fill('Username', 'alice'); await d.fill('Authenticator code', '204817'); await d.fill('New password', 'a-new-long-password'); await d.click('Set new password and sign in'); }, ready: '[data-view="recover"] .notice' }),
  recover('weak', { fixture: f => { f.recover = 'weak'; }, steps: async d => { await d.fill('Username', 'alice'); await d.fill('Authenticator code', '204817'); await d.fill('New password', 'short'); await d.click('Set new password and sign in'); }, ready: '[data-view="recover"] [aria-invalid="true"]' }),
  recover('rate-limited', { fixture: f => { f.recover = 'rate-limited'; }, steps: async d => { await d.fill('Username', 'alice'); await d.fill('Authenticator code', '204817'); await d.fill('New password', 'a-new-long-password'); await d.click('Set new password and sign in'); }, ready: '[data-view="recover"] .notice' }),
  settings('profile', { hash: '#account/profile', ready: '[data-view="profile"]' }),
  settings('indexing', { hash: '#account/profile', fixture: withIndexing, ready: INDEXING_CARD }),
  settings('indexing-opt-in', { hash: '#account/profile', fixture: f => withIndexing(f, { defaultEnabled: false, allowOptIn: true, allowOptOut: false }), ready: INDEXING_CARD }),
  settings('indexing-managed', { hash: '#account/profile', fixture: f => {
    withIndexing(f); f.indexing.choices.set('alice', 'enabled'); f.indexing.overrides.set('alice', 'disabled');
  }, ready: INDEXING_CARD }),
  settings('declarative', { hash: '#account/profile', fixture: f => { Object.assign(f.profile, { source: 'declarative', email: null, totp: { required: false, state: 'none' }, manage: { email: false, password: false, totp: false, users: true, enrollment: true, reset: true } }); }, ready: '[data-view="profile"]' }),
  settings('password', { hash: '#account/password', ready: '[data-view="password"]' }),
  settings('totp', { hash: '#account/two-factor', ready: '[data-view="two-factor"]' }),
  settings('totp-replace', { hash: '#account/two-factor', steps: d => d.click('Replace authenticator…'), ready: '[data-account-totp-replace] [data-account-qr] i' }),
  settings('totp-toggle', { hash: '#account/two-factor', steps: d => d.click('Require a code at every sign-in'), ready: 'dialog[open]' }),
  settings('tokens', { hash: TOKENS, ready: TOKEN_ROWS }),
  settings('tokens-new', { hash: TOKENS, steps: d => newToken(d, 'laptop-cli'), ready: '[data-account-token-form]' }),
  settings('tokens-invalid', { hash: TOKENS, steps: async d => { await newToken(d, '   '); await d.click('Create token'); }, ready: '[data-account-token-form] [aria-invalid="true"]' }),
  settings('tokens-secret', { hash: TOKENS, steps: mintToken, ready: '[data-account-secret]' }),
  settings('tokens-copied', { hash: TOKENS, steps: async d => { await mintToken(d); await d.click('Reveal'); await d.click('Copy secret'); }, ready: '[data-account-secret] .chip-ok' }),
  settings('tokens-leave', { hash: TOKENS, steps: async d => { await mintToken(d); await d.click('Reveal'); await d.click('I have saved it'); }, ready: 'dialog[open]' }),
  settings('tokens-unverified', { hash: TOKENS, steps: async d => { await mintToken(d); d.fake.state.account = 'down'; document.dispatchEvent(new Event('account:invalidate')); }, ready: '[data-account-unverified]' }),
  settings('tokens-revoke', { hash: TOKENS, steps: async d => { await d.wait(TOKEN_ROWS); await d.click('Revoke ci-collector-02'); }, ready: 'dialog[open]' }),
  settings('tokens-long', { hash: TOKENS, fixture: f => { for (let k = 1; k <= 26; k++) f.tokens.push({ ...f.tokens[2], id: `00000000-0000-4000-8000-${String(300040 + k).padStart(12, '0')}`, name: `laptop-cli-${k}`, scopes: f.app === 'chronicle' ? (k % 3 ? ['Ingest'] : ['Read', 'Raw']) : ['api'] }); }, ready: TOKEN_ROWS }),
  settings('tokens-uncertain', { hash: TOKENS, fixture: f => { f.mint = 'lost'; }, steps: async d => { await newToken(d, 'lost-reply-token'); await d.click('Create token'); }, ready: '[data-account-uncertain]' }),
  settings('tokens-loading', { hash: TOKENS, fixture: f => { f.account = 'loading'; }, ready: '[data-view="tokens"] .skeleton' }),
  settings('tokens-error', { hash: TOKENS, fixture: f => { f.account = 'error'; }, ready: '[data-view="tokens"] .notice-danger' }),
  settings('tokens-empty', { hash: TOKENS, fixture: f => { f.tokens = []; }, ready: '[data-view="tokens"] .empty:not([hidden])' }),
  settings('legacy', { hash: TOKENS, fixture: f => { f.policy = null; f.profile = null; }, ready: TOKEN_ROWS }),
  settings('tokens-long-strings', { hash: TOKENS, fixture: longStrings, steps: async d => { await d.wait(TOKEN_ROWS); await d.click('Show'); await newToken(d, LONG_TOKEN_NAME); await d.click('Create token'); }, ready: '[data-account-secret]' }),
  users('default', {}),
  users('indexing', { fixture: f => { withIndexing(f); f.indexing.choices.set('heidi', 'disabled'); }, ready: INDEXING_USERS }),
  users('indexing-declarative', { fixture: f => {
    withIndexing(f); f.profile = null; f.policy = null; f.users.find(user => user.id === f.user.id).source = 'declarative';
  }, ready: INDEXING_USERS }),
  users('indexing-override', { fixture: withIndexing, steps: async d => { await d.wait(INDEXING_USERS); await userMenu(d, 'Indexing…'); }, ready: 'dialog[open]' }),
  users('pending', { steps: d => d.click('Pending approval'), ready: 'tr[data-row-id="bob"]' }),
  users('menu', { steps: async d => { await d.wait('tr[data-row-id="erin"]'); await d.click('Actions for erin'); }, ready: '[role="menu"]:not([hidden])' }),
  users('approve', { steps: async d => { await d.wait('tr[data-row-id="bob"]'); await d.click('Approve bob…'); }, ready: 'dialog[open]' }),
  users('reject', { steps: async d => { await d.wait('tr[data-row-id="bob"]'); await d.click('Approve bob…'); await d.click('Reject application…'); }, ready: 'dialog[open]' }),
  users('enroll', { steps: async d => { await d.click('Enroll user'); await d.fill('Username', 'carol'); }, ready: '[data-account-enroll-form]' }),
  users('enroll-link', { steps: async d => { await d.click('Enroll user'); await d.fill('Username', 'carol'); await d.click('Create invitation link'); }, ready: '[data-account-link]' }),
  users('disable', { steps: d => userMenu(d, 'Disable account…'), ready: 'dialog[open]' }),
  users('grant-admin', { steps: d => userMenu(d, 'Grant admin…'), ready: 'dialog[open]' }),
  users('reset', { steps: d => userMenu(d, 'Reset credentials…'), ready: 'dialog[open]' }),
  users('reset-link', { steps: async d => { await userMenu(d, 'Reset credentials…'); await d.fill('Your current password', FAKE_PASSWORD); await d.click('Create reset link'); }, ready: '[data-account-link]' }),
  users('long-strings', { fixture: longStrings, steps: async d => { await d.wait('tr[data-row-id="bob"]'); await d.click(`Approve ${longLogin('bob')}…`); }, ready: 'dialog[open]' }),
  users('signup-only', { fixture: f => { f.profile.manage.enrollment = false; f.policy.enrollment = false; }, steps: async d => { await d.wait('tr[data-row-id="erin"]'); await d.click('Actions for erin'); }, ready: '[role="menu"]:not([hidden])' })
]);
