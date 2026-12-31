// Node tests of the DOM-free account client (shared/account-web/account-client.js); fake fetch, no network, no timers.
// Run: nix develop .#chronicle --command node --test shared/account-web/tests/account-client.test.mjs
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import { isDeepStrictEqual } from 'node:util';
import {
  AccountApiError, AccountOwnerChangedError, AccountResponseError, accountRequest, actionStart, base32Decode, base32Encode, beginSignIn,
  captureEnrollmentFragment, captureSignInFragment, createAccountClient, declarationText, enrollmentLink, generateTotpSecret, indexingControls,
  loadEnrollment, loadSignup, loginInitial, otpauthUri, parseSignInFragment, qrMatrix, recoveryInitial, runAction, signInReturnPath,
  submitEnrollment, submitLogin, submitRecovery, submitSignup
} from '../account-client.js';
import { UEBA_MEDIA_TYPE, decodeAccountRequest, decodeAccountResponse, encodeAccountRequest, encodeAccountResponse } from '../account-ueba.js';

const ROOT = '/api/account/v1';
const OWNER = { id: 'alice', login: 'alice', displayName: 'alice', actor: 'actor-alice' };
const POLICY = { signup: true, approval: true, enrollment: true, reset: true, issuer: 'Haystack (memory.example.net)', username: { pattern: '^[a-z][a-z0-9_-]{2,31}$' }, password: { minLength: 12, maxLength: 1024 }, totp: { algorithm: 'SHA1', digits: 6, period: 30, secretBytes: 20 } };
const PROFILE = { user: OWNER, source: 'imperative', admin: true, email: 'alice@example.net', totp: { required: false, state: 'ok' }, manage: { email: true, password: true, totp: true, users: true, enrollment: true, reset: true } };
const SECRET_BYTES = Uint8Array.from({ length: 20 }, (_, i) => i + 1);
const FIXED_CRYPTO = { getRandomValues: array => { array.set(SECRET_BYTES.subarray(0, array.length)); return array; } };
const SECRET = 'AEBAGBAFAYDQQCIKBMGA2DQPCAIREEYU';

const reply = (status, body, headers = {}) => ({ status, body, headers });
const frame = (status, bytes, headers = {}) => new Response(bytes, { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE, ...headers } });
const failure = (status, code, headers = {}) => reply(status, { error: { code, message: 'sanitized' } }, headers);
// A fake fetch answering from a queue; every request is recorded with its parsed body.
function fakeFetch(...responses) {
  const calls = [];
  const fetch = async (url, options) => {
    assert.equal(options.headers.Accept, UEBA_MEDIA_TYPE);
    assert.equal(options.headers['Content-Type'], options.method === 'POST' ? UEBA_MEDIA_TYPE : undefined);
    const body = options.body === undefined ? null : decodeAccountRequest(options.method, url, options.body);
    calls.push({ url, method: options.method, actor: options.headers['X-Account-Actor'] ?? null, body });
    const next = responses.shift();
    if (next === undefined) throw new Error(`unexpected request ${options.method} ${url}`);
    if (next instanceof Error) throw next;
    if (next instanceof Response) return next;
    return frame(next.status, encodeAccountResponse(options.method, url, next.status, next.body), next.headers);
  };
  return { calls, client: createAccountClient({ fetch, requestTimeoutMs: 1000, signal: null }) };
}
const recorder = () => { const states = []; return { states, emit: state => states.push(state) }; };
const phases = states => states.map(state => state.phase);
// Proof-carrying values are compared in memory; failures report request indices, member names and booleans only.
const bodyMismatches = (calls, expected) => calls.length !== expected.length ? [`${calls.length} requests, ${expected.length} expected`]
  : calls.flatMap((call, index) => isDeepStrictEqual(call.body, expected[index]) ? [] : [`request ${index}: members ${Object.keys(call.body).sort().join(',')}`]);
const CREDENTIALS = { login: 'alice', password: 'correct horse battery' };
// A state that may hold a password or a code is compared in memory; a failure shows its member names and a boolean.
const assertState = (state, expected) => assert.deepEqual({ members: Object.keys(state).sort().join(), equal: isDeepStrictEqual(state, expected) },
  { members: Object.keys(expected).sort().join(), equal: true });

const OWN_INDEXING = { userId: 'alice', admin: false, defaultEnabled: true, allowOptIn: false, allowOptOut: true, enabled: true, choice: 'inherit', override: 'inherit' };
const MANAGED_INDEXING = { userId: 'collector-bot', displayName: 'Collector', defaultEnabled: true, enabled: true, choice: 'inherit', override: 'inherit' };

test('indexing permits only the available direction, and reset clears a choice even without that direction flag', () => {
  const disabled = { ...OWN_INDEXING, choice: 'disabled', enabled: false };
  assert.deepEqual(indexingControls(OWN_INDEXING), { toggle: 'disabled', reset: false });
  assert.deepEqual(indexingControls(disabled), { toggle: null, reset: true });
  assert.deepEqual(indexingControls({ ...disabled, allowOptOut: false }), { toggle: null, reset: true });
  assert.deepEqual(indexingControls({ ...OWN_INDEXING, enabled: false, defaultEnabled: false, allowOptIn: true, allowOptOut: false }), { toggle: 'enabled', reset: false });
  assert.deepEqual(indexingControls({ ...disabled, allowOptIn: true, override: 'enabled', enabled: true }), { toggle: null, reset: false });
});

test('indexing reads validate their independent API shapes, check the owner, and keep typed 404 distinguishable', async () => {
  const indexing = value => encodeAccountResponse('GET', ROOT + '/indexing', 200, value);
  assert.throws(() => indexing({ ...OWN_INDEXING, allowOptOut: 'true' }));
  const malformed = indexing(OWN_INDEXING), other = indexing({ ...OWN_INDEXING, allowOptOut: false });
  malformed[malformed.findIndex((byte, i) => byte !== other[i])] = 2; // an invalid boolean on the wire
  const { client, calls } = fakeFetch(reply(200, OWN_INDEXING), reply(200, { users: [MANAGED_INDEXING] }), reply(200, { ...OWN_INDEXING, userId: 'erin' }),
    frame(200, malformed), reply(200, { users: [{ ...MANAGED_INDEXING, override: 'force-on' }] }), failure(404, 'not-found'));
  assert.deepEqual(await client.indexing('alice'), OWN_INDEXING);
  assert.deepEqual(await client.adminIndexing(), [MANAGED_INDEXING]);
  await assert.rejects(client.indexing('alice'), AccountOwnerChangedError);
  await assert.rejects(client.indexing('alice'), AccountResponseError);
  await assert.rejects(client.adminIndexing(), AccountResponseError);
  await assert.rejects(client.indexing('alice'), error => error instanceof AccountApiError && error.status === 404);
  assert.deepEqual(calls.slice(0, 2), ['/indexing', '/admin/indexing'].map(path => ({ url: `/api/account/v1${path}`, method: 'GET', actor: null, body: null })));
});

test('indexing writes use the supplied fresh actor without /profile, preserve proof failures and reject an owner mismatch', async () => {
  const { client, calls } = fakeFetch(reply(200, { ...OWN_INDEXING, enabled: false, choice: 'disabled' }),
    failure(403, 'proof-rejected'), reply(200, { ok: true }), reply(200, { ...OWN_INDEXING, userId: 'erin' }));
  const run = (name, target, input, actor) => runAction(client, actionStart(name, target), OWNER.id, input, () => {}, actor);
  await assert.rejects(client.setIndexing(OWNER.id, undefined, { choice: 'disabled' }), AccountResponseError);
  assert.equal((await run('set-indexing', null, { choice: 'disabled', currentPassword: 'ignored' }, 'fresh-alice')).phase, 'done');
  const rejected = await run('set-indexing-override', 'collector-bot', { override: 'enabled', currentPassword: 'wrong' }, 'fresh-alice');
  assert.equal(rejected.phase, 'proof');
  assert.equal(rejected.error.code, 'proof-rejected');
  assert.equal((await run('set-indexing-override', 'collector-bot', { override: 'inherit', currentPassword: 'correct' }, 'fresh-alice')).phase, 'done');
  assert.equal((await run('set-indexing', null, { choice: 'inherit' }, 'fresh-alice')).phase, 'owner-changed');
  assert.deepEqual(calls.map(({ url, method, actor, body }) => [url, method, actor, body]), [
    ['/indexing', { choice: 'disabled' }], ['/admin/indexing', { userId: 'collector-bot', override: 'enabled', currentPassword: 'wrong' }],
    ['/admin/indexing', { userId: 'collector-bot', override: 'inherit', currentPassword: 'correct' }], ['/indexing', { choice: 'inherit' }]
  ].map(([path, body]) => [`/api/account/v1${path}`, 'POST', 'fresh-alice', body]));
});

test('base32 matches the RFC 4648 vectors without padding and rejects non-canonical text', () => {
  const vectors = [['', ''], ['f', 'MY'], ['fo', 'MZXQ'], ['foo', 'MZXW6'], ['foob', 'MZXW6YQ'], ['fooba', 'MZXW6YTB'], ['foobar', 'MZXW6YTBOI']];
  for (const [plain, encoded] of vectors) {
    const bytes = new TextEncoder().encode(plain);
    assert.equal(base32Encode(bytes), encoded);
    assert.deepEqual(base32Decode(encoded), bytes);
  }
  for (const bad of ['MY======', 'my', 'M', 'MZ', '1', 'MZXW6YTBO']) assert.throws(() => base32Decode(bad), bad);
});

test('TOTP secret generation uses 20 injected random bytes in a 32-character base32 form', () => {
  const secret = generateTotpSecret(FIXED_CRYPTO);
  assert.equal(secret, SECRET);
  assert.match(secret, /^[A-Z2-7]{32}$/);
  assert.deepEqual(base32Decode(secret), SECRET_BYTES);
});

test('otpauth URI follows the design format and escapes issuer and username', () => {
  assert.equal(otpauthUri({ issuer: 'Haystack (memory.example.net)', username: 'alice', secret: SECRET }),
    `otpauth://totp/Haystack%20%28memory.example.net%29:alice?secret=${SECRET}&issuer=Haystack%20%28memory.example.net%29&algorithm=SHA1&digits=6&period=30`);
  assert.equal(otpauthUri({ issuer: 'A&B: ü/#', username: 'a?b', secret: SECRET }),
    `otpauth://totp/A%26B%3A%20%C3%BC%2F%23:a%3Fb?secret=${SECRET}&issuer=A%26B%3A%20%C3%BC%2F%23&algorithm=SHA1&digits=6&period=30`);
  assert.throws(() => otpauthUri({ issuer: 'x', username: 'y', secret: 'MZXW6YTB' }));
});

// References were produced by libqrencode 4.1.1 (independent implementation, GPL; used only to generate data):
//   printf %s "$payload" | qrencode -8 -l M -m 0 -t ASCII -o -      (ASCII: two characters per module)
// and reduced to SHA-256 over rows of '1'/'0' joined by '\n'; the version 1 matrix is kept in full for inspection.
// The same encoder was also swept against qrencode over 746 payloads of all 40 versions and decoded with
// zxing-cpp 3.1.1 (see the unit report); only the fixed cases below are kept as tests.
const QR_V1_HELLO = [
  '111111100110001111111', '100000100110001000001', '101110100100101011101', '101110100011001011101', '101110100110101011101', '100000101001101000001',
  '111111101010101111111', '000000000001100000000', '100101101100010100000', '001011000010001000011', '000110111100110001101', '111011001001000001011',
  '011010110010101010000', '000000001101000110101', '111111100010010101110', '100000101011110110000', '101110100001001110001', '101110101101000101111',
  '101110100110100010101', '100000100110011000000', '111111101111100101010'
];
const sha256 = text => createHash('sha256').update(text).digest('hex');
const matrixText = matrix => matrix.map(row => row.map(module => (module ? '1' : '0')).join('')).join('\n');
const LONGEST_USERNAME = 'abcdefghijklmnopqrstuvwxyz012345';
const QR_REFERENCES = [
  { name: 'version 3: a payload whose mask choice depends on libqrencode\'s rounded dark-module balance', payload: 'uWvX.EglR"GQPFUr/YZc`749*PqdX2L]R\'^A`,C', bytes: 39, size: 29, sha256: '5cd15afb8b0c948aae6967bb9f05c6face1ac575b8beb4b1dc6711b2d19ac4e8' },
  { name: 'version 10: default issuer, 32-character username (worst case of design 4.2.1)', payload: otpauthUri({ issuer: 'Haystack (memory.example.net)', username: LONGEST_USERNAME, secret: SECRET }), bytes: 200, size: 57, sha256: '09cf7f2c4602bc36db856d9202706c8f547205c6df7c0158f76aa4d72cf74c64' },
  { name: 'version 13: long configured issuer', payload: otpauthUri({ issuer: 'Haystack: Memory Service (very-long-hostname-for-the-memory.example.net)', username: LONGEST_USERNAME, secret: SECRET }), bytes: 298, size: 69, sha256: '0b6cc1a727a7e28fa73c610f0298368c7a2bb42bc14892fd67f66e418c0d80e5' }
];

test('QR matrices equal the libqrencode 4.1.1 output (byte mode, level M; versions 1, 3, 10 and 13)', () => {
  assert.equal(matrixText(qrMatrix('hello')), QR_V1_HELLO.join('\n'));
  for (const { name, payload, bytes, size, sha256: digest } of QR_REFERENCES) {
    const matrix = qrMatrix(payload);
    assert.equal(new TextEncoder().encode(payload).length, bytes, name);
    assert.equal(matrix.length, size, name);
    assert.equal(sha256(matrixText(matrix)), digest, name);
  }
  assert.throws(() => qrMatrix('x'.repeat(2332)));
});

test('login refuses legacy JSON and mislabeled, incomplete or concatenated frames, also for errors', async () => {
  const path = ROOT + '/login';
  for (const [status, value] of [[200, { user: OWNER }], [401, { error: { code: 'totp-required', message: 'challenge' } }]]) {
    const bytes = encodeAccountResponse('POST', path, status, value);
    for (const response of [frame(status, JSON.stringify(value), { 'Content-Type': 'application/json' }),
      frame(status, JSON.stringify(value)), frame(status, bytes, { 'Content-Type': `${UEBA_MEDIA_TYPE}; charset=utf-8` }),
      frame(status, bytes.slice(0, -1)), frame(status, Uint8Array.of(...bytes, ...bytes))]) {
      await assert.rejects(fakeFetch(response).client.login({ ...CREDENTIALS, totp: null }), AccountResponseError);
    }
  }
  for (const change of [{ login: 1 }, { password: 'a\0b' }, { password: '\ud800' }, { totp: null }, { extra: 'unexpected' }]) {
    assert.throws(() => encodeAccountRequest('POST', path, { ...CREDENTIALS, ...change }), error => !String(error).includes(CREDENTIALS.password));
  }
  assert.throws(() => decodeAccountRequest('POST', path, new TextEncoder().encode(JSON.stringify(CREDENTIALS))));
});

test('account and token transport keeps the actor and ordered scopes; a proxy 401 cannot sign the user out', async () => {
  const token = { id: 'my-token', name: '試験', source: 'issued', createdAt: null, revoked: false, scopes: ['Read', 'OperateJobs'] };
  const listing = { user: OWNER, tokens: [token], scopes: token.scopes };
  const minted = { token, secret: 'synthetic-once' };
  const issue = { name: token.name, scopes: token.scopes };
  const fetch = async (url, options) => {
    assert.equal(options.headers.Accept, UEBA_MEDIA_TYPE);
    assert.equal(options.headers['X-Account-Scopes'], 'all');
    if (options.method === 'GET') {
      assert.equal(options.body, undefined);
      assert.equal(options.headers['Content-Type'], undefined);
      return frame(200, encodeAccountResponse('GET', url, 200, listing));
    }
    assert.equal(options.headers['X-Account-Actor'], OWNER.actor);
    assert.deepEqual(decodeAccountRequest('POST', url, options.body), issue);
    return frame(200, encodeAccountResponse('POST', url, 200, minted));
  };
  const listed = await accountRequest(fetch, 'GET', '', null, null, null);
  assert.deepEqual(listed.data, listing);
  const issued = await accountRequest(fetch, 'POST', '/tokens', issue, listed.data.user.actor, null);
  assert.deepEqual(issued.data, minted);
  const proxy = async () => frame(401, '{}', { 'Content-Type': 'application/json' });
  await assert.rejects(accountRequest(proxy, 'GET', '', null, null, null), AccountResponseError);
  const notFound = { error: { code: 'not-found', message: 'missing' } };
  const bytes = encodeAccountResponse('GET', ROOT + '/unknown', 404, notFound);
  assert.deepEqual(decodeAccountResponse('GET', ROOT + '/unknown', 404, bytes), notFound);
  assert.throws(() => decodeAccountResponse('GET', ROOT, 200, bytes));
});

test('login: password step, then second factor, holds credentials only in memory states', async () => {
  const { calls, client } = fakeFetch(failure(401, 'totp-required'), failure(401, 'unauthorized'), failure(429, 'rate-limited', { 'Retry-After': '90' }), reply(200, { user: OWNER }));
  const { states, emit } = recorder();
  let state = await submitLogin(client, loginInitial(), { login: 'alice', password: 'correct horse battery', totp: null }, emit);
  assertState(state, { phase: 'second-factor', credentials: CREDENTIALS, error: null });
  state = await submitLogin(client, state, { totp: '000000' }, emit);
  assertState(state, { phase: 'second-factor', credentials: CREDENTIALS, error: { code: 'rejected', retryAfter: null } });
  state = await submitLogin(client, state, { totp: '111111' }, emit);
  assertState(state, { phase: 'second-factor', credentials: CREDENTIALS, error: { code: 'rate-limited', retryAfter: 90 } });
  state = await submitLogin(client, state, { totp: '222222' }, emit);
  assertState(state, { phase: 'done', user: OWNER });
  assert.deepEqual(bodyMismatches(calls, [
    { login: 'alice', password: 'correct horse battery' },
    { login: 'alice', password: 'correct horse battery', totp: '000000' },
    { login: 'alice', password: 'correct horse battery', totp: '111111' },
    { login: 'alice', password: 'correct horse battery', totp: '222222' }
  ]), []);
  assert.ok(calls.every(call => call.url === '/api/account/v1/login' && call.method === 'POST' && call.actor === null));
  assert.deepEqual(phases(states), ['submitting', 'second-factor', 'submitting', 'second-factor', 'submitting', 'second-factor', 'submitting', 'done']);
});

test('login: an optional code of the credentials step is sent with them, none when absent, and never kept for the second step', async () => {
  const { calls, client } = fakeFetch(failure(401, 'unauthorized'), failure(401, 'totp-required'), failure(401, 'unauthorized'), reply(200, { user: OWNER }));
  const { states, emit } = recorder();
  let state = await submitLogin(client, loginInitial(), { login: 'alice', password: 'correct horse battery', totp: '123456' }, emit);
  assertState(state, { phase: 'credentials', error: { code: 'rejected', retryAfter: null } });
  // A code-carrying first step answered with totp-required: the kept credentials are login and password only.
  state = await submitLogin(client, state, { login: 'alice', password: 'correct horse battery', totp: '234567' }, emit);
  assertState(state, { phase: 'second-factor', credentials: CREDENTIALS, error: null });
  state = await submitLogin(client, state, { totp: '345678' }, emit);
  assertState(state, { phase: 'second-factor', credentials: CREDENTIALS, error: { code: 'rejected', retryAfter: null } });
  state = await submitLogin(client, loginInitial(), { login: 'alice', password: 'correct horse battery', totp: null }, emit);
  assertState(state, { phase: 'done', user: OWNER });
  assert.deepEqual(bodyMismatches(calls, [
    { login: 'alice', password: 'correct horse battery', totp: '123456' },
    { login: 'alice', password: 'correct horse battery', totp: '234567' },
    { login: 'alice', password: 'correct horse battery', totp: '345678' },
    { login: 'alice', password: 'correct horse battery' }
  ]), []);
  assert.ok(states.filter(item => item.phase === 'submitting').every(item => Object.keys(item.credentials).sort().join() === 'login,password'), 'no submitting state holds a code');
});

test('login: a correct password of a pending account yields pending-approval without a session', async () => {
  const { client } = fakeFetch(failure(403, 'pending-approval'));
  const state = await submitLogin(client, loginInitial(), { login: 'bob', password: 'correct horse battery', totp: null }, () => {});
  assertState(state, { phase: 'pending-approval' });
});

test('signup: approval mode ends in pending-approval without a user (202) and keeps the secret meanwhile', async () => {
  const { calls, client } = fakeFetch(reply(200, POLICY), reply(202, { status: 'pending' }));
  const { states, emit } = recorder();
  let state = await loadSignup(client, FIXED_CRYPTO, emit);
  assert.deepEqual([state.phase, state.secret, state.policy.approval], ['form', SECRET, true]);
  const values = { username: 'bob', email: 'bob@example.net', password: 'correct horse battery', totpCode: '123456', requireTotp: false };
  state = await submitSignup(client, state, values, emit);
  assert.deepEqual(state, { phase: 'pending-approval' });
  assert.deepEqual(phases(states), ['loading-policy', 'form', 'submitting', 'pending-approval']);
  assert.deepEqual(calls.map(call => [call.method, call.url, call.body]), [
    ['GET', '/api/account/v1/policy', null],
    ['POST', '/api/account/v1/signup', { username: 'bob', email: 'bob@example.net', password: 'correct horse battery', totpSecret: SECRET, totpCode: '123456', requireTotp: false }]
  ]);
  for (const stored of states) assert.ok(!JSON.stringify(stored).includes('correct horse'));
});

test('signup: field errors keep the form and secret; 403 closes; a contradictory body is unavailable', async () => {
  const values = { username: 'bob', email: 'bob@example.net', password: 'correct horse battery', totpCode: '123456', requireTotp: true };
  const { client } = fakeFetch(reply(200, POLICY), failure(409, 'username-unavailable'), failure(400, 'weak-password'), failure(400, 'totp-mismatch'), failure(429, 'rate-limited', { 'Retry-After': '30' }),
    frame(200, encodeAccountResponse('POST', ROOT + '/signup', 202, { status: 'pending' })), failure(403, 'forbidden'));
  let state = await loadSignup(client, FIXED_CRYPTO, () => {});
  const codes = [];
  for (let attempt = 0; attempt < 5; attempt++) {
    state = await submitSignup(client, state, values, () => {});
    assert.equal(state.phase, 'form');
    assert.equal(state.secret, SECRET);
    codes.push(state.error);
  }
  assert.deepEqual(codes, [
    { code: 'username-unavailable', retryAfter: null }, { code: 'weak-password', retryAfter: null }, { code: 'totp-mismatch', retryAfter: null },
    { code: 'rate-limited', retryAfter: 30 }, { code: 'unavailable', retryAfter: null }
  ]);
  assert.equal((await submitSignup(client, state, values, () => {})).phase, 'closed');
});

test('enrollment: invalid link on 404; invitation redeem sends the e-mail, a reset omits it; fragment is captured once', async () => {
  const gone = fakeFetch(failure(404, 'not-found'));
  assert.equal((await loadEnrollment(gone.client, FIXED_CRYPTO, 'stale-code', () => {})).phase, 'invalid-link');

  const expiresAt = '2026-11-18T00:00:00Z';
  const redeem = fakeFetch(reply(200, { username: 'carol', kind: 'invite', expiresAt }), reply(200, { user: OWNER }), reply(200, { username: 'carol', kind: 'reset', expiresAt }), reply(200, { user: OWNER }));
  let state = await loadEnrollment(redeem.client, FIXED_CRYPTO, 'the-code', () => {});
  assert.deepEqual([state.phase, state.username, state.kind, state.secret], ['form', 'carol', 'invite', SECRET]);
  await assert.rejects(submitEnrollment(redeem.client, state, { email: null, password: 'correct horse battery', totpCode: '123456', requireTotp: false }, () => {}));
  assert.equal((await submitEnrollment(redeem.client, state, { email: 'c@example.net', password: 'correct horse battery', totpCode: '123456', requireTotp: false }, () => {})).phase, 'done');
  state = await loadEnrollment(redeem.client, FIXED_CRYPTO, 'the-code', () => {});
  await submitEnrollment(redeem.client, state, { email: null, password: 'correct horse battery', totpCode: '123456', requireTotp: true }, () => {});
  assert.deepEqual(redeem.calls.filter(call => call.url.endsWith('/redeem')).map(call => call.body), [
    { code: 'the-code', password: 'correct horse battery', totpSecret: SECRET, totpCode: '123456', requireTotp: false, email: 'c@example.net' },
    { code: 'the-code', password: 'correct horse battery', totpSecret: SECRET, totpCode: '123456', requireTotp: true }
  ]);

  const replaced = [];
  const location = { hash: '#account-enroll=abc_DEF-123', pathname: '/app/', search: '?x=1' };
  assert.equal(captureEnrollmentFragment({ location, history: { replaceState: (...args) => replaced.push(args) } }), 'abc_DEF-123');
  assert.deepEqual(replaced, [[null, '', '/app/?x=1']]);
  assert.equal(captureEnrollmentFragment({ location: { ...location, hash: '#/browse' }, history: { replaceState: () => assert.fail('must not rewrite') } }), null);
  assert.equal(enrollmentLink('https://h.example.net', 'abc'), 'https://h.example.net/#account-enroll=abc');
});

test('recovery: any rejection is one generic state; weak password, rate limit and success are distinct', async () => {
  const { calls, client } = fakeFetch(failure(401, 'unauthorized'), failure(400, 'weak-password'), failure(429, 'rate-limited', { 'Retry-After': '900' }), reply(200, { user: OWNER }));
  const values = { username: 'alice', totp: '123456', password: 'correct horse battery' };
  const errors = [];
  let state = recoveryInitial();
  for (let attempt = 0; attempt < 3; attempt++) { state = await submitRecovery(client, state, values, () => {}); errors.push(state.error); }
  assert.deepEqual(errors, [{ code: 'rejected', retryAfter: null }, { code: 'weak-password', retryAfter: null }, { code: 'rate-limited', retryAfter: 900 }]);
  assert.deepEqual(await submitRecovery(client, state, values, () => {}), { phase: 'done', user: OWNER });
  assert.ok(calls.every(call => call.url === '/api/account/v1/recover' && call.body.username === 'alice'));
});

test('require-TOTP toggle: confirm, fresh profile read supplies the actor, owner change stops before the POST', async () => {
  const { calls, client } = fakeFetch(reply(200, PROFILE), reply(200, { ok: true }), reply(200, { ...PROFILE, user: { ...OWNER, id: 'mallory', actor: 'actor-mallory' } }));
  const { states, emit } = recorder();
  const start = actionStart('set-totp-required', null);
  assert.equal(start.phase, 'confirm');
  const done = await runAction(client, start, 'alice', { required: true, totp: '123456' }, emit);
  assert.deepEqual(done, { phase: 'done', action: 'set-totp-required', target: null, result: { ok: true } });
  assert.deepEqual(calls.map(call => [call.method, call.url, call.actor, call.body]), [
    ['GET', '/api/account/v1/profile', null, null],
    ['POST', '/api/account/v1/profile/totp-required', 'actor-alice', { required: true, totp: '123456' }]
  ]);
  assert.deepEqual(phases(states), ['saving', 'done']);
  assert.deepEqual(await runAction(client, start, 'alice', { required: true, totp: '123456' }, () => {}), { phase: 'owner-changed' });
  assert.equal(calls.length, 3);
});

test('admin list: approve reports a claimed name, reject deletes, both use the fresh actor', async () => {
  const { calls, client } = fakeFetch(reply(200, PROFILE), failure(409, 'username-unavailable'), reply(200, PROFILE), reply(200, { ok: true }));
  const approve = await runAction(client, actionStart('approve-user', 'bob'), 'alice', null, () => {});
  assert.deepEqual(approve, { phase: 'confirm', action: 'approve-user', target: 'bob', error: { code: 'username-unavailable', retryAfter: null } });
  const reject = await runAction(client, actionStart('reject-user', 'bob'), 'alice', null, () => {});
  assert.equal(reject.phase, 'done');
  assert.deepEqual(calls.filter(call => call.method === 'POST').map(call => [call.url, call.actor, call.body]), [
    ['/api/account/v1/admin/users/bob/approve', 'actor-alice', {}],
    ['/api/account/v1/admin/users/bob/reject', 'actor-alice', {}]
  ]);
});

test('admin flag change and reset prompt for the current password, which is never kept in a state', async () => {
  const enrollment = { id: 'enrollment-1', username: 'bob', kind: 'reset', createdBy: 'alice', createdAt: '2026-11-17T00:00:00Z', expiresAt: '2026-11-18T00:00:00Z' };
  const { calls, client } = fakeFetch(reply(200, PROFILE), failure(403, 'proof-rejected'), reply(200, PROFILE), failure(429, 'rate-limited', { 'Retry-After': '60' }), reply(200, PROFILE), reply(200, { enrollment, code: 'the-code' }));
  const { states, emit } = recorder();
  let state = actionStart('set-user-admin', 'bob');
  assert.equal(state.phase, 'proof');
  state = await runAction(client, state, 'alice', { admin: true, currentPassword: 'wrong password!' }, emit);
  assert.deepEqual(state, { phase: 'proof', action: 'set-user-admin', target: 'bob', error: { code: 'proof-rejected', retryAfter: null } });
  state = await runAction(client, state, 'alice', { admin: true, currentPassword: 'wrong password!' }, emit);
  assert.deepEqual(state.error, { code: 'rate-limited', retryAfter: 60 });
  const reset = await runAction(client, actionStart('reset-user', 'bob'), 'alice', { currentPassword: 'right password!!' }, emit);
  assert.deepEqual(reset.result, { enrollment, code: 'the-code' });
  assert.deepEqual(calls.filter(call => call.method === 'POST').map(call => [call.url, call.body]), [
    ['/api/account/v1/admin/users/bob/admin', { admin: true, currentPassword: 'wrong password!' }],
    ['/api/account/v1/admin/users/bob/admin', { admin: true, currentPassword: 'wrong password!' }],
    ['/api/account/v1/admin/users/bob/reset', { currentPassword: 'right password!!' }]
  ]);
  for (const stored of states) assert.ok(!JSON.stringify(stored).includes('password!'));
});

// Provider sign-in (docs/drafts/20261226-1330-sso-plan/design.md §7.1, §10).
const MANAGED = { id: 'bob-stone', login: 'bob-stone', displayName: 'bob-stone', type: 'user', source: 'imperative', status: 'pending', admin: false, email: 'bob.stone@example.org', createdAt: '2026-12-26T13:52:00Z', createdVia: 'signup', createdBy: null, approvedBy: null, totpRequired: false, totpState: 'none', locked: false, pendingEnrollment: null };
const MANAGED_IDENTITY = { provider: 'acme-id', scope: 'https://login.example.org', subject: 'subject-1', login: 'bob.stone@example.org', name: 'Bob Stone', email: null, checkedAt: '2026-12-26T13:52:00Z', outcome: 'review', rule: null, declaration: { provider: 'acme-id', subject: 'subject-1' } };
const OWN_IDENTITY = { provider: 'acme-id', label: 'Acme ID', login: null, name: 'Bob Stone', checkedAt: '2026-12-26T13:52:00Z' };
const SIGN_IN_PROVIDER = { name: 'acme-id', kind: 'oidc', enabled: true, label: 'Acme ID', redirect: 'https://memory.example.net/api/account/v1/sso/acme-id/callback', settings: [{ name: 'issuer', value: 'https://login.example.org' }], keysFetchedAt: null };
const SIGN_IN_RULE = { name: 'staff', provider: 'acme-id', everyone: false, asserted: [{ attribute: 'group', values: ['staff'] }], identity: null, outcome: 'admit' };
const SIGN_IN_METHODS = { origin: 'https://memory.example.net', sessionDays: 7, otherwise: 'deny', passwordForm: 'shown', providers: [SIGN_IN_PROVIDER], rules: [SIGN_IN_RULE], switches: { signup: true, approval: true, enrollment: true, reset: true } };
const SIGN_IN_OFF = { origin: null, sessionDays: null, otherwise: null, passwordForm: null, providers: [], rules: [], switches: SIGN_IN_METHODS.switches };

test('provider sign-in: the replies of today and the new members are taken, and each new member malformed makes its reply invalid', async () => {
  const users = (...identities) => ({ users: [{ ...MANAGED, identities, standing: 'waiting', credentials: 'none' }] });
  const methods = (provider, rule) => ({ ...SIGN_IN_METHODS, providers: [{ ...SIGN_IN_PROVIDER, ...provider }], rules: [{ ...SIGN_IN_RULE, ...rule }] });
  // A wrong primitive, missing required member or null in an omitted member cannot be expressed
  // by the typed sender. A typed but contradictory value must still fail at the receiving client.
  const READS = [
    { path: '/policy', read: client => client.policy(), taken: [POLICY, { ...POLICY, providers: [], passwordForm: 'shown' }, { ...POLICY, providers: [{ name: 'acme-id', label: 'Acme ID' }], passwordForm: 'folded' }],
      invalid: [{ ...POLICY, providers: null }, { ...POLICY, providers: [{ name: 'acme-id' }] }, { ...POLICY, providers: 'acme-id' }, { ...POLICY, passwordForm: null }],
      refused: [{ ...POLICY, providers: [{ name: '', label: 'Acme ID' }] }, { ...POLICY, passwordForm: 'hidden' }] },
    { path: '/profile', read: client => client.profile(), taken: [PROFILE, { ...PROFILE, identities: [] }, { ...PROFILE, identities: [OWN_IDENTITY, { ...OWN_IDENTITY, login: null, name: null, checkedAt: null }] }],
      invalid: [{ ...PROFILE, identities: null }, { ...PROFILE, identities: [{ ...OWN_IDENTITY, provider: 7 }] }, { ...PROFILE, identities: [{ ...OWN_IDENTITY, checkedAt: 0 }] }, { ...PROFILE, identities: ['acme-id'] }],
      refused: [{ ...PROFILE, identities: [{ ...OWN_IDENTITY, label: '' }] }] },
    { path: '/admin/users', read: client => client.adminUsers(), taken: [{ users: [MANAGED] }, users(), users(MANAGED_IDENTITY), { users: [{ ...MANAGED, identities: [], standing: null, credentials: null }] },
      users({ ...MANAGED_IDENTITY, scope: null, login: null, name: null, checkedAt: null, outcome: null, declaration: { provider: 'acme-id', scope: 'https://login.example.org', subject: 'subject-1' } }), users({ ...MANAGED_IDENTITY, declaration: undefined })],
      invalid: [{ users: [{ ...MANAGED, identities: {} }] }, users({ ...MANAGED_IDENTITY, rule: 3 }), users({ ...MANAGED_IDENTITY, declaration: null }),
        users({ ...MANAGED_IDENTITY, declaration: { provider: 'acme-id' } }), users({ ...MANAGED_IDENTITY, declaration: { provider: 'acme-id', subject: 'subject-1', scope: null } })],
      refused: [{ users: [{ ...MANAGED, standing: 'pending' }] }, { users: [{ ...MANAGED, credentials: 'password' }] }, { users: [{ ...MANAGED, createdVia: 'sso' }] },
        users({ ...MANAGED_IDENTITY, subject: '' }), users({ ...MANAGED_IDENTITY, outcome: 'allow' })] },
    { path: '/admin/sign-in', read: client => client.signInMethods(), taken: [SIGN_IN_METHODS, SIGN_IN_OFF, methods({ enabled: false, keysFetchedAt: '2026-12-26T08:12:00Z', settings: [] }, { everyone: true, asserted: [] }),
      methods({}, { asserted: [], identity: { subject: 'subject-1' } }), methods({}, { asserted: [], identity: { subject: 'subject-1', scope: 'https://login.example.org' } })],
      invalid: [{ ...SIGN_IN_METHODS, providers: null }, { ...SIGN_IN_METHODS, sessionDays: '7' }, { ...SIGN_IN_METHODS, switches: { signup: true } },
        methods({ enabled: 'yes' }, {}), methods({ redirect: null }, {}), methods({ settings: [{ name: 'issuer' }] }, {}), methods({ settings: { issuer: 'https://login.example.org' } }, {}),
        methods({}, { everyone: null }), methods({}, { asserted: [{ attribute: 'group', values: 'staff' }] }), methods({}, { identity: { scope: 'https://login.example.org' } })],
      refused: [{ ...SIGN_IN_METHODS, otherwise: 'allow' }, { ...SIGN_IN_METHODS, passwordForm: 'hidden' }, methods({}, { outcome: 'allow' })] }
  ];
  for (const [index, { path, read, taken, invalid, refused }] of READS.entries()) {
    for (const [at, body] of taken.entries()) await assert.doesNotReject(read(fakeFetch(reply(200, body)).client), `read ${index}, reply ${at} is taken`);
    for (const [at, body] of invalid.entries()) assert.throws(() => encodeAccountResponse('GET', ROOT + path, 200, body), `read ${index}, invalid shape ${at} is refused`);
    for (const [at, body] of refused.entries()) await assert.rejects(read(fakeFetch(reply(200, body)).client), AccountResponseError, `read ${index}, malformed reply ${at} is refused`);
    const bytes = encodeAccountResponse('GET', ROOT + path, 200, taken[0]);
    await assert.rejects(read(fakeFetch(frame(200, bytes.slice(0, -1))).client), AccountResponseError);
  }
});

test('provider sign-in: the start posts the return path without an actor, and only an https address or one of the page\'s own origin is a destination', async () => {
  const ORIGIN = 'http://127.0.0.1:8123';
  const begin = response => { const fake = fakeFetch(response); return beginSignIn(fake.client, { name: 'acme id', returnTo: '/browse?x=1', origin: ORIGIN }).then(result => ({ result, calls: fake.calls })); };
  const started = await begin(reply(200, { location: 'https://login.example.org/authorize?state=abc' }));
  assert.deepEqual(started.calls, [{ url: '/api/account/v1/sso/acme%20id/start', method: 'POST', actor: null, body: { returnTo: '/browse?x=1' } }]);
  assert.deepEqual(started.result, { phase: 'leaving', href: 'https://login.example.org/authorize?state=abc' });
  assert.deepEqual((await begin(reply(200, { location: `${ORIGIN}/dummy/authorize?state=abc` }))).result, { phase: 'leaving', href: `${ORIGIN}/dummy/authorize?state=abc` }, 'the development provider of the page\'s own origin');
  const refused = code => ({ phase: 'refused', error: { code, retryAfter: null } });
  for (const location of ['javascript:alert(1)', 'data:text/html,<p>x</p>', 'http://login.example.org/authorize', 'http://127.0.0.1:9/authorize', `blob:${ORIGIN}/0b0b0b0b-0000-4000-8000-000000000001`,
    'file:///etc/hostname', '/dummy/authorize', '//login.example.org/authorize', 'login.example.org']) {
    assert.deepEqual((await begin(reply(200, { location }))).result, refused('unavailable'), `${location} is not a destination`);
  }
  assert.deepEqual((await begin(reply(200, { location: '' }))).result, refused('unavailable'), 'an answer without a location');
  assert.deepEqual((await begin(failure(404, 'not-found'))).result, refused('gone'));
  assert.deepEqual((await begin(failure(429, 'rate-limited', { 'Retry-After': '120' }))).result, { phase: 'refused', error: { code: 'rate-limited', retryAfter: 120 } });
  for (const response of [failure(503, 'unavailable'), failure(400, 'invalid'), failure(403, 'forbidden'), new TypeError('Failed to fetch')]) assert.deepEqual((await begin(response)).result, refused('unavailable'));

});

test('provider sign-in: the page sends its path and query as the return path, and / when the server would refuse their form', () => {
  const sent = (pathname, search) => signInReturnPath({ pathname, search });
  for (const [pathname, search] of [['/', ''], ['/app/', '?view=inbox'], ['/a/b', '?q=%23x&r=a%5Cb'], [`/${'a'.repeat(511)}`, ''], [`/${'a'.repeat(500)}`, '?view=inbox'], [`/${'\u{1F600}'.repeat(511)}`, '']]) {
    assert.equal(sent(pathname, search), pathname + search, 'a path of the form the server takes is sent as it is (at most 512 code points)');
  }
  // One address for each form the server refuses, wrong in that respect alone. (A backslash as second character is also "a backslash".)
  const REFUSED = [['no leading slash', 'app/', '?view=inbox'], ['a slash as second character', '//app.example.org/', ''], ['a backslash as second character', '/\\app.example.org/', ''],
    ['a backslash in the path', '/app/a\\b', ''], ['a backslash in the query', '/app/', '?next=\\app.example.org'], ['a number sign', '/app/', '?view=inbox#section'],
    ['a control character', '/app/', '?view=in\u0000box'], ['a tab', '/app/\tinbox', ''], ['a delete character', '/app/\u007finbox', ''], ['a C1 control character', '/app/\u0085inbox', ''],
    ['513 characters', `/${'a'.repeat(512)}`, ''], ['513 characters with the query', `/${'a'.repeat(501)}`, '?view=inbox'], ['513 code points', `/${'\u{1F600}'.repeat(512)}`, '']];
  for (const [form, pathname, search] of REFUSED) assert.equal(sent(pathname, search), '/', form);
});

test('provider sign-in: the returned fragment selects one of seven outcomes, names only a provider of the policy and a username of its pattern, and is removed from the address', () => {
  const policy = { ...POLICY, providers: [{ name: 'acme-id', label: 'Acme ID' }, { name: 'github', label: 'GitHub' }] };
  const parse = text => parseSignInFragment(`#account-sso=${text}`, policy);
  // The words of the callback (design R59).
  for (const word of ['ok', 'pending', 'refused', 'cancelled', 'failed', 'rate-limited', 'unavailable']) assert.deepEqual(parse(`${word}&provider=github&user=bob-stone`), { outcome: word, provider: 'github', user: 'bob-stone' }, word);
  assert.deepEqual(parse('rate-limited'), { outcome: 'rate-limited', provider: null, user: null });
  for (const word of ['', 'OK', 'ok ', 'admitted', 'ok%20', '<b>ok</b>', 'toString', 'ok=1']) assert.equal(parse(`${word}&provider=github`).outcome, 'failed', `"${word}" is no outcome`);
  for (const provider of ['microsoft', 'GitHub', 'github%20', ' github', '', 'Acme ID', '<img src=x onerror=alert(1)>', 'github&provider=acme-id', '__proto__']) {
    assert.equal(parse(`refused&provider=${provider}`).provider, null, `provider "${provider}" is not one of the policy`);
  }
  for (const user of ['Bob', 'bob stone', 'b', '<script>alert(1)</script>', 'bob-stone%0a', 'bob-stone&user=alice', `a${'b'.repeat(32)}`, 'x bob-stone', '']) {
    assert.equal(parse(`pending&provider=github&user=${user}`).user, null, `user "${user}" is no username`);
  }
  assert.equal(parseSignInFragment('#account-sso=pending&user=ok-then-more', { ...policy, username: { pattern: '[a-z]{2}' } }).user, null, 'the pattern is matched whole');
  assert.equal(parseSignInFragment('#account-sso=pending&user=bob-stone', { ...policy, username: { pattern: '(' } }).user, null, 'a pattern that does not compile matches nothing');
  assert.deepEqual(parseSignInFragment('#account-sso=pending&provider=github&user=bob-stone', POLICY), { outcome: 'pending', provider: null, user: 'bob-stone' }, 'a policy without providers lists none');
  assert.deepEqual(parseSignInFragment('#account-sso=pending&provider=github&user=bob-stone', null), { outcome: 'pending', provider: null, user: null }, 'no policy');
  for (const hash of ['', '#account/users', '#account-enroll=abc', '#account-sso', '#Account-sso=ok']) assert.equal(parseSignInFragment(hash, policy), null, `"${hash}" is no returned sign-in`);

  const replaced = [];
  const location = { hash: '#account-sso=pending&provider=github&user=bob-stone', pathname: '/app/', search: '?x=1' };
  assert.equal(captureSignInFragment({ location, history: { replaceState: (...args) => replaced.push(args) } }), location.hash);
  assert.deepEqual(replaced, [[null, '', '/app/?x=1']]);
  assert.equal(captureSignInFragment({ location: { ...location, hash: '#account/users' }, history: { replaceState: () => assert.fail('must not rewrite') } }), null);
});

test('provider sign-in: the declaration to copy holds the members configuration reads, and the scope only where the server gave it', () => {
  assert.deepEqual(JSON.parse(declarationText({ provider: 'github', subject: '1234567', note: 'not a member of the configuration' })), { provider: 'github', subject: '1234567' });
  assert.deepEqual(JSON.parse(declarationText({ provider: 'acme-id', subject: 'subject-1', scope: 'https://login.example.org' })), { provider: 'acme-id', scope: 'https://login.example.org', subject: 'subject-1' });
});
