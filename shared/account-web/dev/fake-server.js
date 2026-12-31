// Fake account HTTP v1 for the harness: answers the injected `fetch` of account.js from an in-memory
// fixture. Development and test scaffolding only; never served by a dashboard.
const API = '/api/account/v1';
const HOUR_MS = 3_600_000;
const DAY_MS = 24 * HOUR_MS;
export const FAKE_PASSWORD = 'correct horse battery';
export const FAKE_WRONG_CODE = '000000';
// The locked account of login mode 'locked' and the one code it accepts.
export const FAKE_LOCKED_LOGIN = 'alice';
export const FAKE_LOCKED_CODE = '246810';
export const FAKE_TAKEN_USERNAME = 'taken';
export const FAKE_ENROLLMENT_CODE = 'Zk3vQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM';
export const FAKE_TOKEN_SECRET = 'chrpat-Zk3vQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKt9f2c';
const MIN_PASSWORD = 12;
const RATE_LIMIT_SECONDS = 840;

const RETURN_PATH_MAX = 512;
// Where the fake's `start` sends the browser unless a test sets `startLocation`.
export const FAKE_PROVIDER_LOCATION = 'https://login.example.org/authorize?client_id=harness';

const iso = offsetMs => new Date(Date.now() + offsetMs).toISOString();
const tokenId = n => `00000000-0000-4000-8000-${String(300000 + n).padStart(12, '0')}`;
const managed = (id, fields) => ({ id, login: id, displayName: id, type: 'user', source: 'imperative', status: 'active', admin: false, email: `${id}@example.org`, createdAt: iso(-30 * DAY_MS), createdVia: 'signup', createdBy: null, approvedBy: 'dmitri', totpRequired: true, totpState: 'ok', locked: false, pendingEnrollment: null, ...fields });

export function baseFixture(app) {
  const scopes = app === 'chronicle' ? ['Ingest', 'Read', 'Raw'] : ['api'];
  const scope = (chronicle, other) => (app === 'chronicle' ? chronicle : other);
  const user = { id: 'alice', login: 'alice', displayName: 'alice', actor: 'actor-alice' };
  const token = (n, name, source, granted, daysAgo, revoked) => ({ id: tokenId(n), name, source, createdAt: source === 'configured' ? null : iso(-daysAgo * DAY_MS), revoked, scopes: granted });
  return {
    app, signedIn: true, user, scopes,
    policy: { signup: true, approval: true, enrollment: true, reset: true, issuer: `${app.charAt(0).toUpperCase()}${app.slice(1)} (${app}.example.org)`, username: { pattern: '^[a-z][a-z0-9_-]{2,31}$' }, password: { minLength: MIN_PASSWORD, maxLength: 1024 }, totp: { algorithm: 'SHA1', digits: 6, period: 30, secretBytes: 20 } },
    profile: { user, source: 'imperative', admin: true, email: 'alice@example.org', totp: { required: false, state: 'ok' }, manage: { email: true, password: true, totp: true, users: true, enrollment: true, reset: true } },
    tokens: [
      token(1, 'collector-static', 'configured', scope(['Ingest'], ['api']), 0, false),
      token(2, 'readonly-dashboard-bot', 'configured', scope(['Read'], ['api']), 0, false),
      token(11, 'devbox-collector', 'issued', scope(['Ingest'], ['api']), 64, false),
      token(14, 'ci-collector-02', 'issued', scope(['Ingest'], ['api']), 45, false),
      token(19, 'search-cli', 'issued', scope(['Read', 'Raw'], ['api']), 28, false),
      token(23, 'mcp-agent', 'issued', scope(['Read'], ['api']), 15, false),
      token(7, 'old-laptop', 'issued', scope(['Ingest'], ['api']), 90, true)
    ],
    users: [
      managed('bob', { status: 'pending', createdAt: iso(-0.5 * HOUR_MS), approvedBy: null, totpRequired: false }),
      managed('frank', { status: 'pending', createdAt: iso(-3 * HOUR_MS), approvedBy: null }),
      managed('alice', { admin: true, createdAt: iso(-76 * DAY_MS) }),
      { ...managed('dmitri', {}), source: 'declarative', displayName: 'Dmitri K.', email: null, admin: true, createdAt: null, createdVia: null, approvedBy: null, totpRequired: null, totpState: 'none' },
      managed('erin', { createdVia: 'enrollment', createdBy: 'dmitri', approvedBy: null, createdAt: iso(-36 * DAY_MS) }),
      managed('grace', { locked: true, totpRequired: false, createdAt: iso(-18 * DAY_MS) }),
      managed('heidi', { status: 'disabled', createdAt: iso(-58 * DAY_MS) }),
      managed('ivan', { createdVia: 'enrollment', createdBy: 'alice', pendingEnrollment: 'reset', createdAt: iso(-69 * DAY_MS) }),
      managed('judy', { admin: true, createdAt: iso(-73 * DAY_MS) }),
      { ...managed('collector-bot', {}), source: 'declarative', type: 'agent', displayName: 'service account', email: null, createdAt: null, createdVia: null, approvedBy: null, totpRequired: null, totpState: 'none' },
      managed('mallory', { totpRequired: false, createdAt: iso(-14 * DAY_MS) }),
      managed('niaj', { createdAt: iso(-9 * DAY_MS) }),
      managed('olivia', { createdVia: 'enrollment', createdBy: 'dmitri', approvedBy: null, createdAt: iso(-6 * DAY_MS) })
    ],
    enrollments: [
      { id: 'enrollment-0001', username: 'carol', kind: 'invite', createdBy: 'alice', createdAt: iso(-1 * HOUR_MS), expiresAt: iso(23 * HOUR_MS) },
      { id: 'enrollment-0002', username: 'ivan', kind: 'reset', createdBy: 'alice', createdAt: iso(-19 * HOUR_MS), expiresAt: iso(5 * HOUR_MS) }
    ],
    indexing: null, // null models deployments with no indexing endpoints
    indexingReadError: false,
    // Behaviour switches used by scenarios: login 'ok' | 'totp' | 'pending' | 'rejected' | 'rate-limited' | 'locked'
    // (a held password lock of FAKE_LOCKED_LOGIN: answered as a wrong password unless the right password comes with
    // FAKE_LOCKED_CODE; every recorded call keeps its body, so whether it carried `totp` is visible);
    // recover 'ok' | 'rejected' | 'weak' | 'rate-limited'; account 'ok' | 'loading' | 'error' | 'down' (network
    // failure of GET /); mint 'ok' | 'lost'; logout 'ok' | 'fail'.
    // Provider sign-in: start 'ok' | 'gone' (404, and the policy loses the provider) | 'rate-limited' | 'unavailable';
    // `startLocation` is where an accepted start sends the browser; `signIn` is the reply of GET /admin/sign-in (null:
    // a server without the route), signInRead 'ok' | 'error' (500). The policy's `providers` and `passwordForm`, the profile's and the users'
    // `identities` are members of those fixtures (withProviderSignIn); a user's `superseded`, `namesake` and `deletable` too (withDuplicates).
    // hold: '<METHOD> <path>': matching requests wait in `pending` (oldest first) until release() / releaseAt(i);
    // each reply is computed when it is released (or when it arrives, with snapshot: true). The hold is cleared
    // when the last pending request is released.
    login: 'ok', recover: 'ok', account: 'ok', mint: 'ok', logout: 'ok', hold: null, snapshot: false, pending: [],
    start: 'ok', startLocation: FAKE_PROVIDER_LOCATION, signIn: null, signInRead: 'ok',
    enrollment: { code: FAKE_ENROLLMENT_CODE, username: 'carol', kind: 'invite', expiresAt: iso(23 * HOUR_MS) },
    nextToken: 31
  };
}

// The fixture of the provider sign-in mock-ups (docs/drafts/20261226-1330-sso-plan/mockups): two providers that are
// on and one that is off, four rules, accounts that provider sign-ins made in each standing, and a declared user with
// an identity. People, hosts and identifiers are invented.
export const FAKE_PROVIDERS = [{ name: 'microsoft', label: 'Microsoft' }, { name: 'github', label: 'GitHub' }];
const identity = (provider, subject, fields) => ({ provider, scope: provider === 'github' ? 'github.com' : '00000000-0000-4000-8000-000000000042', subject, login: null, name: null, email: null, checkedAt: iso(-6 * HOUR_MS), outcome: 'admit', rule: null, declaration: { provider, subject }, ...fields });
const made = (id, standing, own, fields) => managed(id, { email: own.email ?? 'unreported@invalid', approvedBy: null, totpRequired: false, totpState: 'none', identities: [own], standing, credentials: 'none', ...fields });
export function withProviderSignIn(f) {
  const origin = `https://${f.app}.example.org`;
  const redirect = name => `${origin}/api/account/v1/sso/${name}/callback`;
  f.policy.providers = FAKE_PROVIDERS.map(provider => ({ ...provider }));
  f.policy.passwordForm = 'shown';
  for (const user of f.users) Object.assign(user, { identities: [], standing: null, credentials: user.source === 'declarative' ? null : 'own' });
  const kept = id => f.users.find(user => user.id === id);
  f.users = [
    made('bob-stone', 'waiting', identity('microsoft', '00000000-0000-4000-8000-000000000b0b', { login: 'bob.stone@example.org', name: 'Bob Stone', email: 'bob.stone@example.org', checkedAt: iso(-0.5 * HOUR_MS), outcome: 'review' }), { status: 'pending', createdAt: iso(-0.5 * HOUR_MS) }),
    kept('frank'), kept('alice'),
    made('carol-diaz', 'admitted', identity('microsoft', '00000000-0000-4000-8000-00000000ca01', { login: 'carol.diaz@example.org', name: 'Carol Diaz', email: 'carol.diaz@example.org', rule: 'acme-staff' }), { createdAt: iso(-24 * DAY_MS) }),
    { ...kept('dmitri'), identities: [identity('microsoft', '00000000-0000-4000-8000-0000000000d1', { login: 'dmitri.k@example.org', name: 'Dmitri K.', checkedAt: iso(-3 * DAY_MS), outcome: null })] },
    made('erin-west', 'approved', identity('github', '10492455', { login: 'erin-west', checkedAt: iso(-4 * DAY_MS), outcome: 'review', rule: 'contractors' }), { approvedBy: 'alice', createdAt: iso(-26 * DAY_MS) }),
    made('grace-lin', 'denied', identity('github', '10492817', { login: 'grace-lin', checkedAt: iso(-2 * DAY_MS), outcome: 'deny', rule: 'ex-contractor' }), { createdAt: iso(-44 * DAY_MS) }),
    kept('heidi'), kept('olivia')];
  f.enrollments = [];
  f.signIn = {
    origin, sessionDays: 7, otherwise: 'review', passwordForm: 'shown',
    providers: [
      { name: 'microsoft', kind: 'oidc', enabled: true, label: 'Microsoft', redirect: redirect('microsoft'), keysFetchedAt: iso(-6 * HOUR_MS),
        settings: [{ name: 'preset', value: 'microsoft' }, { name: 'tenant', value: '00000000-0000-4000-8000-000000000042' }, { name: 'clientId', value: '00000000-0000-4000-8000-000000001001' }, { name: 'clientAuthentication', value: 'secret' }] },
      { name: 'github', kind: 'github', enabled: true, label: 'GitHub', redirect: redirect('github'), keysFetchedAt: null,
        settings: [{ name: 'clientId', value: 'Iv1.0000000000000001' }, { name: 'organisations', value: 'acme, acme-contractors' }] },
      { name: 'acme-id', kind: 'oidc', enabled: false, label: 'Acme ID', redirect: redirect('acme-id'), keysFetchedAt: null,
        settings: [{ name: 'issuer', value: 'https://login.accounts.example.org' }, { name: 'clientId', value: '' }, { name: 'clientAuthentication', value: 'secret' }] }],
    rules: [
      { name: 'ex-contractor', provider: 'github', everyone: false, asserted: [], identity: { subject: '10492817' }, outcome: 'deny' },
      { name: 'acme-staff', provider: 'microsoft', everyone: false, asserted: [{ attribute: 'group', values: ['00000000-0000-4000-8000-00000000a11c'] }], identity: null, outcome: 'admit' },
      { name: 'acme-github', provider: 'github', everyone: false, asserted: [{ attribute: 'organisation', values: ['acme'] }], identity: null, outcome: 'admit' },
      { name: 'contractors', provider: 'github', everyone: false, asserted: [{ attribute: 'organisation', values: ['acme-contractors'] }], identity: null, outcome: 'review' }],
    switches: { signup: f.policy.signup, approval: f.policy.approval, enrollment: f.policy.enrollment, reset: f.policy.reset }
  };
}
// The fixture of the duplicates of declared users (docs/drafts/20261231-0000-assigned-identity-duplicates/design.md §5.1),
// as a server lists them after it reconciled. Beside the declared dmitri, whose Microsoft identity configuration assigns:
// the account that identity signed in to before (superseded; kept, because it holds something) and one that no identity
// reaches any more (stranded; it holds nothing). Beside the declared nora, to whom nothing is assigned: an application
// and an account in use whose derived names had to avoid hers (namesakes). And an account disabled by hand that holds
// nothing.
export function withDuplicates(f) {
  withProviderSignIn(f);
  const kept = id => f.users.find(user => user.id === id);
  const { declaration, ...assigned } = kept('dmitri').identities[0];
  f.users = [
    kept('bob-stone'),
    made('nora-3', 'waiting', identity('github', '10493001', { login: 'nora', name: 'Nora P.', checkedAt: iso(-0.5 * HOUR_MS), outcome: 'review' }), { status: 'pending', createdAt: iso(-0.5 * HOUR_MS), namesake: 'nora' }),
    kept('alice'), kept('carol-diaz'), kept('dmitri'),
    made('dmitri-2', null, { ...assigned, outcome: 'admit' }, { status: 'disabled', email: 'dmitri.k@example.org', approvedBy: 'alice', createdAt: iso(-12 * DAY_MS), superseded: { by: 'dmitri' }, deletable: false }),
    managed('dmitri-k', { status: 'disabled', email: 'dmitri.k@example.org', approvedBy: 'alice', createdAt: iso(-40 * DAY_MS), totpRequired: false, totpState: 'none', identities: [], standing: null, credentials: 'none', superseded: { by: null }, deletable: true }),
    { ...kept('erin-west'), status: 'disabled', deletable: true },
    { ...managed('nora', {}), source: 'declarative', displayName: 'Nora P.', email: null, createdAt: null, createdVia: null, approvedBy: null, totpRequired: null, totpState: 'none', identities: [], standing: null, credentials: null },
    made('nora-2', 'admitted', identity('microsoft', '00000000-0000-4000-8000-0000000000a2', { login: 'nora.p@example.org', name: 'Nora P.', email: 'nora.p@example.org', rule: 'acme-staff' }), { admin: true, createdAt: iso(-20 * DAY_MS), namesake: 'nora' })];
}
// R53 of the design: a path of the page's own origin.
const validReturnPath = path => typeof path === 'string' && [...path].length <= RETURN_PATH_MAX && path.startsWith('/') && !['/', '\\'].includes(path.charAt(1)) && !/[\\#\p{Cc}]/u.test(path);

const json = (status, body, headers) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers } });
const failure = (status, code, headers) => json(status, { error: { code, message: 'sanitized' } }, headers);
const ok = () => json(200, { ok: true }, {});
const rateLimited = () => failure(429, 'rate-limited', { 'Retry-After': String(RATE_LIMIT_SECONDS) });

// Returns { fetch, calls }. `onCall` receives every recorded request (the browser checks expose one across reloads).
export function createFakeAccountServer(fixture, onCall) {
  const calls = [];
  const state = fixture;
  const signedIn = () => state.signedIn;
  const actorOk = call => call.actor === state.user.actor;
  const issued = (kind, username) => {
    const enrollment = { id: `enrollment-${String(state.nextToken++).padStart(4, '0')}`, username, kind, createdBy: state.user.id, createdAt: iso(0), expiresAt: iso(DAY_MS) };
    state.enrollments = state.enrollments.filter(entry => entry.username !== username).concat(enrollment);
    return json(200, { enrollment, code: FAKE_ENROLLMENT_CODE }, {});
  };

  function indexingFor(userId) {
    const { defaultEnabled, choices, overrides } = state.indexing;
    const choice = choices.get(userId) ?? 'inherit', override = overrides.get(userId) ?? 'inherit';
    const selected = override === 'inherit' ? choice : override;
    return { userId, defaultEnabled, enabled: selected === 'inherit' ? defaultEnabled : selected === 'enabled', choice, override };
  }
  function ownIndexing() {
    const { admin, allowOptIn, allowOptOut } = state.indexing;
    return { ...indexingFor(state.user.id), admin, allowOptIn, allowOptOut };
  }
  const targetable = user => user.status !== 'pending' && (state.profile !== null || user.source === 'declarative');
  const validChoice = choice => ['inherit', 'enabled', 'disabled'].includes(choice);

  function handle(call) {
    const { method, path, body } = call;
    if (path === '/login' && method === 'POST') {
      if (state.login === 'locked') return body.login === FAKE_LOCKED_LOGIN && body.password === FAKE_PASSWORD && body.totp === FAKE_LOCKED_CODE ? json(200, { user: state.user }, {}) : failure(401, 'unauthorized', {});
      if (state.login === 'rejected' || body.password !== FAKE_PASSWORD) return failure(401, 'unauthorized', {});
      if (state.login === 'pending') return failure(403, 'pending-approval', {});
      if (state.login === 'rate-limited') return rateLimited();
      if (state.login === 'totp' && body.totp === undefined) return failure(401, 'totp-required', {});
      if (state.login === 'totp' && body.totp === FAKE_WRONG_CODE) return failure(401, 'unauthorized', {});
      return json(200, { user: state.user }, {});
    }
    const start = /^\/sso\/([^/]+)\/start$/.exec(path);
    if (start !== null && method === 'POST') {
      const name = decodeURIComponent(start[1]);
      const offered = state.policy === null || state.policy.providers === undefined ? [] : state.policy.providers;
      if (!offered.some(provider => provider.name === name)) return failure(404, 'not-found', {});
      if (Object.keys(body).length !== 1 || !validReturnPath(body.returnTo)) return failure(400, 'invalid', {});
      if (state.start === 'gone') { state.policy.providers = offered.filter(provider => provider.name !== name); return failure(404, 'not-found', {}); }
      if (state.start === 'rate-limited') return rateLimited();
      if (state.start === 'unavailable') return failure(503, 'unavailable', {});
      return json(200, { location: state.startLocation }, {});
    }
    if (path === '/policy' && method === 'GET') return state.policy === null ? failure(404, 'not-found', {}) : json(200, state.policy, {});
    if (path === '/signup' && method === 'POST') {
      if (state.policy === null || !state.policy.signup) return failure(404, 'not-found', {});
      if (body.username === FAKE_TAKEN_USERNAME) return failure(409, 'username-unavailable', {});
      if (body.password.length < MIN_PASSWORD) return failure(400, 'weak-password', {});
      if (body.totpCode === FAKE_WRONG_CODE) return failure(400, 'totp-mismatch', {});
      return state.policy.approval ? json(202, { status: 'pending' }, {}) : json(200, { status: 'active', user: state.user }, {});
    }
    if (path === '/enrollments/inspect' && method === 'POST') {
      if (state.policy === null || body.code !== state.enrollment.code) return failure(404, 'not-found', {});
      const { username, kind, expiresAt } = state.enrollment;
      return json(200, { username, kind, expiresAt }, {});
    }
    if (path === '/enrollments/redeem' && method === 'POST') {
      if (body.code !== state.enrollment.code) return failure(404, 'not-found', {});
      if (body.totpCode === FAKE_WRONG_CODE) return failure(400, 'totp-mismatch', {});
      return json(200, { user: { ...state.user, id: state.enrollment.username, login: state.enrollment.username } }, {});
    }
    if (path === '/recover' && method === 'POST') {
      if (state.policy === null) return failure(404, 'not-found', {});
      if (state.recover === 'weak') return failure(400, 'weak-password', {});
      if (state.recover === 'rate-limited') return rateLimited();
      if (state.recover === 'rejected' || body.totp === FAKE_WRONG_CODE) return failure(401, 'unauthorized', {});
      return json(200, { user: state.user }, {});
    }
    if (!signedIn()) return failure(401, 'unauthorized', {});
    if (path === '' && method === 'GET') {
      if (state.account === 'loading') return new Promise(() => {});
      if (state.account === 'down') throw new TypeError('Failed to fetch');
      if (state.account === 'error') return failure(500, 'unavailable', {});
      // Chronicle names its account-plane scope OperateJobs only to a request that asks for every scope.
      return json(200, { user: state.user, tokens: state.tokens, scopes: state.app === 'chronicle' && call.scopes === 'all' ? [...state.scopes, 'OperateJobs'] : state.scopes }, {});
    }
    if (path === '/profile' && method === 'GET') return state.profile === null ? failure(404, 'not-found', {}) : json(200, state.profile, {});
    if (path === '/indexing' || path === '/admin/indexing') {
      if (state.indexing === null) return failure(404, 'not-found', {});
      if (path === '/admin/indexing' && !state.indexing.admin) return failure(403, 'forbidden', {});
      if (method === 'GET') {
        if (state.indexingReadError) return failure(500, 'unavailable', {});
        return json(200, path === '/indexing' ? ownIndexing() : {
          users: state.users.filter(targetable).map(user => ({ ...indexingFor(user.id), displayName: user.displayName }))
        }, {});
      }
    }
    if (method === 'GET' && path === '/admin/users') return state.profile === null || !state.profile.admin ? failure(404, 'not-found', {}) : json(200, { users: state.users }, {});
    if (method === 'GET' && path === '/admin/sign-in') return state.signIn === null || state.profile === null ? failure(404, 'not-found', {}) : !state.profile.admin ? failure(403, 'forbidden', {}) : state.signInRead === 'error' ? failure(500, 'unavailable', {}) : json(200, state.signIn, {});
    if (method === 'GET' && path === '/admin/enrollments') return state.profile === null ? failure(404, 'not-found', {}) : json(200, { enrollments: state.enrollments }, {});
    if (method !== 'POST') return failure(404, 'not-found', {});
    if (!actorOk(call)) return failure(409, 'conflict', {});
    if (path === '/logout') { if (state.logout === 'fail') return failure(500, 'unavailable', {}); state.signedIn = false; return ok(); }
    if (path === '/indexing') {
      const { choice } = body;
      if (Object.keys(body).length !== 1 || !validChoice(choice)) return failure(400, 'invalid', {});
      const live = ownIndexing();
      if (live.override !== 'inherit' || (choice === 'enabled' && !live.allowOptIn) || (choice === 'disabled' && !live.allowOptOut)) return failure(403, 'forbidden', {});
      state.indexing.choices.set(state.user.id, choice);
      return json(200, ownIndexing(), {});
    }
    if (path === '/admin/indexing') {
      const { userId, override, currentPassword } = body;
      if (!validChoice(override) || Object.keys(body).length !== 3) return failure(400, 'invalid', {});
      if (currentPassword !== FAKE_PASSWORD) return failure(403, 'proof-rejected', {});
      if (!state.users.some(user => user.id === userId && targetable(user))) return failure(404, 'not-found', {});
      state.indexing.overrides.set(userId, override);
      return ok();
    }
    if (path === '/tokens') {
      if (state.mint === 'lost') { state.tokens.push({ id: tokenId(state.nextToken++), name: body.name, source: 'issued', createdAt: iso(0), revoked: false, scopes: body.scopes }); throw new TypeError('Failed to fetch'); }
      const token = { id: tokenId(state.nextToken++), name: body.name, source: 'issued', createdAt: iso(0), revoked: false, scopes: body.scopes };
      state.tokens.push(token);
      return json(200, { token, secret: FAKE_TOKEN_SECRET }, {});
    }
    const revoke = /^\/tokens\/([^/]+)\/revoke$/.exec(path);
    if (revoke !== null) { state.tokens.find(token => token.id === decodeURIComponent(revoke[1])).revoked = true; return ok(); }
    if (path === '/profile/email') { state.profile.email = body.email; return ok(); }
    if (path === '/profile/password') return body.currentPassword === FAKE_PASSWORD ? ok() : failure(403, 'proof-rejected', {});
    if (path === '/profile/totp') return body.currentPassword !== FAKE_PASSWORD ? failure(403, 'proof-rejected', {}) : body.totpCode === FAKE_WRONG_CODE ? failure(400, 'totp-mismatch', {}) : ok();
    if (path === '/profile/totp-required') { if (body.totp === FAKE_WRONG_CODE) return failure(403, 'proof-rejected', {}); state.profile.totp.required = body.required; return ok(); }
    if (path === '/admin/enrollments') return body.username === FAKE_TAKEN_USERNAME ? failure(409, 'username-unavailable', {}) : issued('invite', body.username);
    const enrollmentRevoke = /^\/admin\/enrollments\/([^/]+)\/revoke$/.exec(path);
    if (enrollmentRevoke !== null) {
      const revoked = state.enrollments.find(entry => entry.id === decodeURIComponent(enrollmentRevoke[1]));
      if (revoked === undefined) return failure(404, 'not-found', {});
      state.enrollments = state.enrollments.filter(entry => entry !== revoked);
      if (revoked.kind === 'reset') state.users.find(user => user.id === revoked.username).pendingEnrollment = null;
      return ok();
    }
    const admin = /^\/admin\/users\/([^/]+)\/([a-z]+)$/.exec(path);
    if (admin !== null) {
      const id = decodeURIComponent(admin[1]), target = state.users.find(user => user.id === id);
      if (target === undefined) return failure(404, 'not-found', {});
      const remove = () => { state.users = state.users.filter(user => user !== target); };
      switch (admin[2]) {
        case 'approve':
          // A superseded or stranded target is not approved: an application goes, an account in use is disabled. An
          // approval names the namesake of its target in `distinctFrom`, and carries the member for no other target.
          if (target.superseded !== undefined) {
            if (target.status === 'pending') { remove(); return failure(404, 'not-found', {}); }
            if (target.status === 'disabled') return failure(404, 'not-found', {});
            Object.assign(target, { status: 'disabled', admin: false, deletable: false }); return failure(403, 'forbidden', {});
          }
          if (Object.keys(body).some(key => key !== 'distinctFrom') || body.distinctFrom !== target.namesake) return failure(400, 'invalid', {});
          target.status = 'active'; target.approvedBy = state.user.id; if (target.standing === 'waiting') target.standing = 'approved'; return ok();
        case 'reject': remove(); return ok();
        case 'enabled':
          if (body.enabled && target.superseded !== undefined) return failure(403, 'forbidden', {});
          target.status = body.enabled ? 'active' : 'disabled'; return ok();
        // A disabled account without credentials of its own, other than the caller's, that holds nothing.
        case 'delete':
          if (target.id === state.user.id || target.source !== 'imperative' || target.credentials !== 'none' || target.status !== 'disabled' || target.deletable !== true) return failure(403, 'forbidden', {});
          remove(); return ok();
        case 'admin': if (body.currentPassword !== FAKE_PASSWORD) return failure(403, 'proof-rejected', {}); target.admin = body.admin; return ok();
        case 'reset': if (target.credentials === 'none') return failure(403, 'forbidden', {}); if (body.currentPassword !== FAKE_PASSWORD) return failure(403, 'proof-rejected', {}); target.pendingEnrollment = 'reset'; return issued('reset', id);
        default: return failure(404, 'not-found', {});
      }
    }
    return failure(404, 'not-found', {});
  }

  function releaseAt(index) {
    const [entry] = state.pending.splice(index, 1);
    if (state.pending.length === 0) state.hold = null;
    entry.resolve(entry.early === null ? Promise.resolve().then(() => handle(entry.call)) : entry.early);
  }
  state.releaseAt = releaseAt;
  state.release = () => releaseAt(0);
  async function fetch(resource, options) {
    const url = new URL(String(resource), 'http://harness');
    if (!url.pathname.startsWith(API)) throw new Error(`The account harness only answers ${API}: ${url.pathname}`);
    const call = { method: options.method, path: url.pathname.slice(API.length), body: options.body === undefined ? null : JSON.parse(options.body), actor: options.headers['X-Account-Actor'] ?? null, scopes: options.headers['X-Account-Scopes'] ?? null };
    calls.push(call); onCall(call);
    if (state.hold !== null && `${call.method} ${call.path}` === state.hold) {
      const early = state.snapshot ? Promise.resolve().then(() => handle(call)) : null;
      return new Promise(resolve => { state.pending.push({ call, resolve, early }); });
    }
    return handle(call);
  }
  return { fetch, calls, state };
}
