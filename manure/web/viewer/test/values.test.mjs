import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ValuesError, valueText, valueChange, valuesOf, valuesClient } from '../src/values.js';
// Behavioral / Active / Blackbox / Atomic: the content protocol of an artifact's values as a page's script speaks it.

const ENDPOINT = 'https://artifact.example/__manure/current';
function info(overrides = {}) {
  return { ValuesInfo: { values: { artifactId: 'a'.repeat(32), editable: true, revision: '3', updatedAt: '2026-12-04T17:00:00Z', entries: [], ...overrides } } };
}
/** A request function that answers each call with what `answer(command, init, url)` gives: `{status, result}`. */
function service(answer) {
  const calls = [];
  const request = async (url, init) => {
    const envelope = JSON.parse(init.body);
    calls.push({ url, init, envelope });
    const { status = 200, result, body } = answer(envelope.command, init, url);
    const text = body ?? JSON.stringify({ requestId: envelope.requestId, result });
    return { ok: status >= 200 && status < 300, status, json: async () => JSON.parse(text) };
  };
  return { calls, request };
}

test('a value is sent as JSON.stringify writes it; what it cannot write is the caller\'s error and names the key', () => {
  assert.equal(valueText('k', { a: [1, null, 'é𐐀'] }), '{"a":[1,null,"é𐐀"]}');
  // Inside a value the rules of JSON.stringify hold, as for every JSON a page sends.
  assert.equal(valueText('k', { list: [undefined, NaN, Infinity], gone: undefined, date: new Date(0) }), '{"list":[null,null,null],"date":"1970-01-01T00:00:00.000Z"}');
  assert.deepEqual(['x', 0, -1.5, true, null, [], {}].map(value => valueText('k', value)), ['"x"', '0', '-1.5', 'true', 'null', '[]', '{}']);
  const cycle = {}; cycle.self = cycle;
  for (const value of [undefined, () => 1, Symbol('s'), 10n, cycle]) assert.throws(() => valueText('the key', value), { name: 'TypeError', message: /"the key"/ });
});

test('an edit sets the own keys of an object and removes the listed keys; an edit of nothing is refused', () => {
  assert.deepEqual(valueChange({ b: 'two', a: 1 }, ['old']), { set: [{ key: 'b', json: '"two"' }, { key: 'a', json: '1' }], remove: ['old'] });
  assert.deepEqual(valueChange({}, ['old']), { set: [], remove: ['old'] });
  const inherited = Object.create({ inherited: 1 }); inherited.own = 2;
  assert.deepEqual(valueChange(inherited, []).set, [{ key: 'own', json: '2' }]);
  for (const [values, remove] of [[{}, []], [null, []], [['a'], []], ['a=1', []], [{ a: 1 }, 'a'], [{ a: 1 }, [1]], [{ a: undefined }, []]]) {
    assert.throws(() => valueChange(values, remove), TypeError);
  }
});

test('an answer becomes values under their own keys, whatever a key is called, with its revision as a number', () => {
  const read = valuesOf(info({ entries: [{ key: 'board', json: '{"columns":["todo"]}' }, { key: '__proto__', json: '{"polluted":true}' },
    { key: 'constructor', json: '1' }, { key: 'n', json: '12' }] }));
  assert.deepEqual(Object.keys(read.values), ['board', '__proto__', 'constructor', 'n']);
  assert.deepEqual(read.values.board, { columns: ['todo'] });
  assert.equal(Object.getPrototypeOf(read.values), Object.prototype);
  assert.equal({}.polluted, undefined);
  assert.deepEqual([read.editable, read.revision, read.updatedAt], [true, 3, '2026-12-04T17:00:00Z']);
  assert.deepEqual(valuesOf(info({ revision: '0', updatedAt: null, editable: false })), { editable: false, revision: 0, updatedAt: null, values: {}, json: {} });
  // The stored texts go along: a number of more digits than a JavaScript number holds is exact there only.
  const exact = valuesOf(info({ entries: [{ key: 'big', json: '9007199254740993' }, { key: 'far', json: '1e400' }, { key: '__proto__', json: ' [1] ' }] }));
  assert.deepEqual([exact.values.big, exact.values.far], [9007199254740992, Infinity]);
  assert.deepEqual(Object.entries(exact.json), [['big', '9007199254740993'], ['far', '1e400'], ['__proto__', ' [1] ']]);
});

test('what is not a values answer of the service is unavailable, never a partial result', () => {
  for (const result of [null, {}, { Ok: {} }, info({ revision: 3 }), info({ revision: '03' }), info({ revision: '-1' }), info({ editable: 'yes' }),
    info({ updatedAt: 5 }), info({ entries: {} }), info({ entries: [{ key: 'k' }] }), info({ entries: [{ key: 1, json: '1' }] }), info({ entries: [{ key: 'k', json: '{' }] })]) {
    assert.throws(() => valuesOf(result), error => error instanceof ValuesError && error.code === 'unavailable');
  }
});

test('load and save speak the content commands to the given address with the page\'s cookies and no other credential', async () => {
  let stored = info({ revision: '0', updatedAt: null });
  const { calls, request } = service(command => {
    if (command.PutValues) stored = info({ revision: '1', entries: command.PutValues.change.set });
    return { result: stored };
  });
  const client = valuesClient(ENDPOINT, request);
  assert.deepEqual(await client.load(), { editable: true, revision: 0, updatedAt: null, values: {}, json: {} });
  const saved = await client.save({ decision: 'approve', count: 2 }, { remove: ['draft'] });
  assert.deepEqual([saved.revision, saved.values], [1, { decision: 'approve', count: 2 }]);
  assert.deepEqual(calls.map(call => call.envelope.command), [{ GetValues: {} },
    { PutValues: { change: { set: [{ key: 'decision', json: '"approve"' }, { key: 'count', json: '2' }], remove: ['draft'] } } }]);
  for (const { url, init, envelope } of calls) {
    assert.equal(url, ENDPOINT);
    assert.deepEqual([init.method, init.credentials, init.redirect], ['POST', 'same-origin', 'error']);
    assert.deepEqual(Object.keys(init.headers).sort(), ['Accept', 'Content-Type']);
    assert.equal(envelope.apiVersion, '1.0.0');
    assert.match(envelope.requestId, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  }
  assert.notEqual(calls[0].envelope.requestId, calls[1].envelope.requestId);
});

test('a refusal is a ValuesError with the server\'s code and status; an edit of nothing is refused before any request', async () => {
  const refusals = { 'not-editable': ['NotEditable', 409], 'too-large': ['TooLarge', 413], 'quota-exceeded': ['QuotaExceeded', 413],
    'rate-limited': ['RateLimited', 429], 'password-required': ['PasswordRequired', 401], 'forbidden': ['Forbidden', 403], 'not-found': ['NotFound', 404],
    'bad-envelope': ['BadEnvelope', 400], 'unavailable': ['Unavailable', 503], 'search-not-ready': ['SearchNotReady', 503] };
  for (const [code, [name, status]] of Object.entries(refusals)) {
    const { request } = service(() => ({ status, result: { Error: { failure: { code: name, message: code, retryAfterSeconds: null } } } }));
    await assert.rejects(valuesClient(ENDPOINT, request).save({ k: 1 }), error => error instanceof ValuesError && error.code === code && error.status === status);
  }
  const { calls, request } = service(() => ({ result: info() }));
  await assert.rejects(valuesClient(ENDPOINT, request).save(), TypeError);
  await assert.rejects(valuesClient(ENDPOINT, request).save({ k: undefined }), TypeError);
  assert.equal(calls.length, 0);
});

test('a refusal is taken from the answer to this request; an answer made before the request was read can only say why it was not read; a refusal of another request is no answer', async () => {
  const ZEROS = '00000000-0000-0000-0000-000000000000';
  const answering = (requestId, code, status) => async (url, init) => ({ ok: false, status,
    json: async () => ({ requestId: requestId(JSON.parse(init.body).requestId), result: { Error: { failure: { code, message: 'x', retryAfterSeconds: null } } } }) });
  const refusal = (requestId, code, status = 409) => valuesClient(ENDPOINT, answering(requestId, code, status)).save({ k: 1 }).then(() => 'accepted', error => error.code);
  assert.equal(await refusal(id => id, 'NotEditable'), 'not-editable');
  // Under the id of zeros: the request was too large to be read, or the service did not take it.
  assert.deepEqual(await Promise.all(['TooLarge', 'BadEnvelope', 'Unavailable', 'BadHost', 'TlsRequired'].map(code => refusal(() => ZEROS, code, 413))),
    ['too-large', 'bad-envelope', 'unavailable', 'bad-host', 'tls-required']);
  // Such an answer says nothing about the artifact: what only a command can answer is not taken from it.
  assert.deepEqual(await Promise.all(['NotEditable', 'NotFound', 'QuotaExceeded', 'PasswordRequired', 'RateLimited'].map(code => refusal(() => ZEROS, code))),
    Array(5).fill('unavailable'));
  assert.equal(await refusal(() => '11111111-1111-4111-8111-111111111111', 'NotEditable'), 'unavailable');
  assert.equal(await refusal(() => undefined, 'NotEditable'), 'unavailable');
});

test('no answer, an answer that is not JSON, an answer to another request and a failure without a code are unavailable', async () => {
  const cases = [
    async () => { throw new TypeError('network'); },
    async () => ({ ok: true, status: 200, json: async () => { throw new SyntaxError('not JSON'); } }),
    async () => ({ ok: true, status: 200, json: async () => ({ requestId: '00000000-0000-4000-8000-000000000000', result: info() }) }),
    async () => ({ ok: false, status: 502, json: async () => ({ error: 'bad gateway' }) }),
    async (url, init) => ({ ok: false, status: 500, json: async () => ({ requestId: JSON.parse(init.body).requestId, result: info() }) }),
  ];
  for (const request of cases) {
    await assert.rejects(valuesClient(ENDPOINT, request).load(), error => error instanceof ValuesError && error.code === 'unavailable');
  }
});
