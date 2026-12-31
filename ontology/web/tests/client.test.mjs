import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ApiClient } from '../.cache/fixtures/web/src/client.js';
import * as C from '../.cache/fixtures/web/src/contracts.js';
import { parseJson } from '../.cache/fixtures/web/src/json.js';
import { WireValidation } from '../.cache/fixtures/web/src/wire-validation.js';
import { wirePlan } from '../.cache/fixtures/generated/typescript/GeneratedWirePlan.js';
import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../.cache/fixtures/generated/typescript/BaboonSharedRuntime.js';
const validation = new WireValidation(wirePlan);
const headers = { 'Content-Type': UEBA_MEDIA_TYPE, 'X-Ontology-Version': '0.1.0' };
const reply = (message, value, status = 200) => new Response(encodeUeba(message.binCodec(), value), { headers, status });
const signal = () => new AbortController().signal;

for (const maximum of [1, 7, 24, 100]) test(`page requests honor the advertised bound ${maximum}`, async () => {
  const client = new ApiClient(async (url, options) => {
    assert.equal(url, '/api/v1/limits'); assert.equal(options.method, 'GET');
    assert.equal(new Headers(options.headers).get('Accept'), UEBA_MEDIA_TYPE);
    assert.equal(new Headers(options.headers).get('Content-Type'), null);
    return reply(C.QueryLimitsResult, new C.QueryLimitsResult(maximum));
  }, validation);
  assert.equal(await client.pageLimit(24, signal()), Math.min(24, maximum));
});
for (const maximum of [0, -1]) test(`invalid advertised page bound ${maximum} fails explicitly`, async () => {
  const client = new ApiClient(async () => reply(C.QueryLimitsResult, new C.QueryLimitsResult(maximum)), validation);
  await assert.rejects(client.pageLimit(24, signal()), /invalid response/);
});

const maximum = 9223372036854775807n;
const validIdentity = { actor: { id: 'fixture-human', kind: 'Human' }, scopes: ['a'], capabilities: ['Read'] };
const status = generation => `{"scope":"a","generation":${generation},"frontier":0,"coveredFrontier":0,"state":"Idle","failure":null,"lastPublicationGeneration":null,"attempt":null}`;

// JSON projections still have an exact schema. They are never a wire fallback,
// including when an old server's body is labelled as the new representation.
async function rejectProjection(operation, message, text) {
  assert.throws(() => validation.normalize(message.jsonCodec(), parseJson(text)));
  const client = new ApiClient(async () => new Response(text, { headers }), validation);
  await assert.rejects(client.get(operation, message, signal()), error => error.code === 'invalid-response');
}
for (const [name, value] of [
  ['numeric actor identifier', { ...validIdentity, actor: { ...validIdentity.actor, id: 42 } }],
  ['string in place of scope array', { ...validIdentity, scopes: 'a' }],
  ['unknown nested member', { ...validIdentity, actor: { ...validIdentity.actor, injected: true } }],
  ['unknown root member', { ...validIdentity, injected: true }],
]) {
  test(`typed response boundary rejects ${name}`, () => rejectProjection('whoami', C.Identity, JSON.stringify(value)));
}

test('requests preserve an exact signed i64 in compact UEBA', async () => {
  let sent = false;
  const client = new ApiClient(async (_url, options) => {
    assert.equal(new Headers(options.headers).get('Accept'), UEBA_MEDIA_TYPE);
    assert.equal(new Headers(options.headers).get('Content-Type'), UEBA_MEDIA_TYPE);
    assert.equal(decodeUeba(C.PresentRequest.binCodec(), options.body).expectedGeneration, maximum);
    sent = true;
    return reply(C.Ack, new C.Ack(true));
  }, validation);
  await client.post('present', new C.PresentRequest('a', [], maximum), C.PresentRequest, C.Ack, signal());
  assert.equal(sent, true);
});

test('server i64 responses retain exact integers beyond Number.MAX_SAFE_INTEGER', async () => {
  const client = new ApiClient(async () => reply(C.CurationStatus, new C.CurationStatus('a', maximum, 0n, 0n, C.CurationState.Idle, undefined, undefined, undefined)), validation);
  const result = await client.post('status', new C.ScopeRequest('a'), C.ScopeRequest, C.CurationStatus, signal());
  assert.equal(result.generation, maximum);
});

test('only a typed failure under the expected media type and version can supply a domain code', async () => {
  const failure = new C.Failure('forbidden', 'not public');
  const bytes = encodeUeba(C.Failure.binCodec(), failure);
  for (const [body, envelope] of [
    [JSON.stringify(failure), { ...headers, 'Content-Type': 'application/json' }],
    [bytes, { ...headers, 'Content-Type': 'application/json' }],
    [bytes, { ...headers, 'Content-Type': UEBA_MEDIA_TYPE + '; charset=utf-8' }],
    [bytes, { ...headers, 'X-Ontology-Version': 'other' }],
    [Buffer.concat([bytes, bytes]), headers],
  ]) {
    const client = new ApiClient(async () => new Response(body, { status: 403, headers: envelope }), validation);
    await assert.rejects(client.get('whoami', C.Identity, signal()), error => error.code === 'invalid-response');
  }
  const client = new ApiClient(async () => reply(C.Failure, failure, 403), validation);
  await assert.rejects(client.get('whoami', C.Identity, signal()), error => error.code === 'forbidden' && !error.message.includes(failure.message));
});

test('legacy JSON, malformed frames, NUL and non-admissible responses fail closed', async () => {
  const actor = new C.Actor('fixture-human', C.ActorKind.Human);
  const bytes = encodeUeba(C.Identity.binCodec(), new C.Identity(actor, ['a'], [C.Capability.Read]));
  const nul = encodeUeba(C.Identity.binCodec(), new C.Identity(actor, ['bad\0scope'], []));
  for (const body of [JSON.stringify(validIdentity), bytes.subarray(0, -1), bytes.with(-1, 0xff), Buffer.concat([bytes, bytes]), nul]) {
    const client = new ApiClient(async () => new Response(body, { headers }), validation);
    await assert.rejects(client.get('whoami', C.Identity, signal()), error => error.code === 'invalid-response');
  }
});

for (const token of ['1.00000000000000001', '1e-999', '-1e-999', '2147483647.0000000001']) {
  test(`fractional raw JSON cannot round into an i32: ${token}`, async () => {
    const record = new C.GraphRecord_Person(new C.ActorRecord(new C.Ref('00000000-0000-4000-8000-000000000001', 1), new C.Actor('fixture', C.ActorKind.Agent)));
    const wire = C.ReadResult.jsonCodec().encode(C.BaboonCodecContext.Default, new C.ReadResult('a', 0n, [record], undefined));
    const text = JSON.stringify(wire).replace('"revision":1', `"revision":${token}`);
    await rejectProjection('read', C.ReadResult, text);
  });
  test(`fractional raw JSON cannot round into an i64: ${token}`, () => rejectProjection('status', C.CurationStatus, status(token)));
}

test('invalid request primitives reject before the fetch boundary', async () => {
  let dispatched = false;
  const client = new ApiClient(async () => { dispatched = true; throw new Error('must not dispatch'); }, validation);
  const request = new C.ReadRequest('a', C.ReadView.History, [new C.Ref('00000000-0000-4000-8000-000000000001', 2147483648)], undefined, 100);
  await assert.rejects(() => client.post('read', request, C.ReadRequest, C.ReadResult, signal()), /invalid request/);
  for (const scope of ['a\0b', 'a\ud800'])
    await assert.rejects(client.post('status', new C.ScopeRequest(scope), C.ScopeRequest, C.CurationStatus, signal()), /invalid request/);
  assert.equal(dispatched, false);
});

test('lossless numeric values are not promoted into string fields', () =>
  rejectProjection('whoami', C.Identity, '{"actor":{"id":9007199254740993,"kind":"Human"},"scopes":["a"],"capabilities":["Read"]}'));

test('missing nullable fields are rejected rather than decoded as absence', () =>
  rejectProjection('status', C.CurationStatus, status(1).replace(',"failure":null', '')));

test('duplicate response fields fail rather than accepting the last scope', () =>
  rejectProjection('status', C.CurationStatus, status(1).replace('"scope":"a"', '"scope":"b","scope":"a"')));
