import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { OntologyHttp, WorkerFailure } from '../.cache/worker/src/http.js';
import { WireValidation } from '../.cache/web/src/wire-validation.js';
import { wirePlan } from '../.cache/generated/typescript/GeneratedWirePlan.js';
import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../.cache/generated/typescript/BaboonSharedRuntime.js';
import { Capsule, CapsuleRequest, Failure, ScopesResult } from '../.cache/generated/typescript/ontology/api/index.js';

const token = 'a'.repeat(43);
const settings = origin => ({ origin, deadlineMs: 1000, maxRequestBytes: 4096, maxResponseBytes: 4096 });
const credentials = { token: async () => token };
const validation = new WireValidation(wirePlan);
const headers = { 'Content-Type': UEBA_MEDIA_TYPE, 'X-Ontology-Version': '0.1.0' };
const scopes = encodeUeba(ScopesResult.binCodec(), new ScopesResult([]));
const failure = (status, code, message) => new Response(encodeUeba(Failure.binCodec(), new Failure(code, message)), { status, headers });
const signal = () => new AbortController().signal;
const capsuleRequest = new CapsuleRequest('scope', '01234567-89ab-4cde-8012-3456789abcde', 'work', undefined, 0n, undefined);

for (const adapter of ['dummy', 'http']) test(`bounded authenticated transport contract: ${adapter}`, async () => {
  let observed;
  let close = async () => {};
  let origin = 'http://127.0.0.1:12345';
  let fetcher = async (url, options) => { observed = { url, headers: new Headers(options.headers), options }; return new Response(scopes, { headers }); };
  if (adapter === 'http') {
    const server = createServer((request, response) => {
      observed = { url: request.url, headers: new Headers(request.headers) };
      response.writeHead(200, headers);
      response.end(scopes);
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    origin = `http://127.0.0.1:${server.address().port}`;
    close = () => new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve()));
    fetcher = fetch;
  }
  try {
    const client = new OntologyHttp(settings(origin), credentials, fetcher, validation);
    const value = await client.get('scopes', ScopesResult, signal());
    assert.deepEqual(value.items, []);
    assert.equal(observed.headers.get('Authorization'), 'Bearer ' + token);
    assert.equal(observed.headers.get('Origin'), origin);
    assert.equal(observed.headers.get('Cookie'), null);
    assert.equal(observed.headers.get('X-Ontology-Version'), '0.1.0');
    assert.equal(observed.headers.get('Accept'), UEBA_MEDIA_TYPE);
    assert.equal(observed.headers.get('Content-Type'), null);
  } finally { await close(); }
});

test('legacy JSON, disguised JSON and unexpected trailing bytes are rejected', async () => {
  for (const body of ['{"items":[],"items":[]}', '{"items":[],"extra":true}', '{"items":[]}', scopes.slice(1), Buffer.concat([scopes, scopes])]) {
    const client = new OntologyHttp(settings('http://127.0.0.1:12345'), credentials, async () => new Response(body, { headers }), validation);
    await assert.rejects(client.get('scopes', ScopesResult, signal()), error => error instanceof WorkerFailure && error.outcome === 'unknown');
  }
});
test('a proxy or old server cannot turn a capsule write into an explicit pre-commit rejection', async () => {
  for (const contentType of ['application/json', UEBA_MEDIA_TYPE + '; charset=utf-8']) {
    const client = new OntologyHttp(settings('http://127.0.0.1:12345'), credentials,
      async () => new Response('{"code":"stale-frontier","message":"retry"}', { status: 409, headers: { ...headers, 'Content-Type': contentType } }), validation);
    await assert.rejects(client.post('capsule', capsuleRequest, CapsuleRequest, Capsule, signal()),
      error => error.code === 'invalid-response-envelope' && error.outcome === 'unknown');
  }
});
test('body capacity is enforced without partial decoding', async () => {
  const client = new OntologyHttp({ ...settings('http://127.0.0.1:12345'), maxResponseBytes: 2 }, credentials, async () => new Response(scopes, { headers }), validation);
  await assert.rejects(client.get('scopes', ScopesResult, signal()), /response-capacity/);
});
test('request capacity counts actual compact bytes before credential acquisition', async () => {
  const length = encodeUeba(CapsuleRequest.binCodec(), capsuleRequest).byteLength;
  let credentialCalls = 0;
  const client = maxRequestBytes => new OntologyHttp({ ...settings('http://127.0.0.1:12345'), maxRequestBytes },
    { token: async () => { credentialCalls++; return token; } }, async (_url, options) => {
      assert.equal(new Headers(options.headers).get('Content-Type'), UEBA_MEDIA_TYPE);
      assert.deepEqual(decodeUeba(CapsuleRequest.binCodec(), options.body), capsuleRequest);
      return failure(409, 'stale-frontier', 'changed');
    }, validation);
  assert.throws(() => client(length - 1).post('capsule', capsuleRequest, CapsuleRequest, Capsule, signal()),
    error => error.code === 'request-capacity' && error.outcome === 'not-sent');
  assert.equal(credentialCalls, 0);
  await assert.rejects(client(length).post('capsule', capsuleRequest, CapsuleRequest, Capsule, signal()),
    error => error.code === 'stale-frontier' && error.outcome === 'rejected');
  assert.equal(credentialCalls, 1);
});
test('abort before credential acquisition cannot dispatch', async () => {
  const controller = new AbortController(); controller.abort(); let calls = 0; let credentialCalls = 0;
  const client = new OntologyHttp(settings('http://127.0.0.1:12345'), { token: async () => { credentialCalls++; return token; } }, async () => { calls++; return new Response(scopes, { headers }); }, validation);
  await assert.rejects(client.get('scopes', ScopesResult, controller.signal), error => error.outcome === 'not-sent');
  assert.equal(calls, 0);
  assert.equal(credentialCalls, 0);
});
test('noncooperative fetch is bounded without claiming rollback', async () => {
  const keepAlive = setTimeout(() => {}, 1000);
  try {
    const client = new OntologyHttp({ ...settings('http://127.0.0.1:12345'), deadlineMs: 20 }, credentials, () => new Promise(() => {}), validation);
    await assert.rejects(client.get('scopes', ScopesResult, signal()), error => error.outcome === 'unknown');
  } finally { clearTimeout(keepAlive); }
});
test('response body deadline cancels the stream and preserves uncertainty', async () => {
  let cancelled = false;
  const body = new ReadableStream({ cancel() { cancelled = true; } });
  const keepAlive = setTimeout(() => {}, 1000);
  try {
    const client = new OntologyHttp({ ...settings('http://127.0.0.1:12345'), deadlineMs: 20 }, credentials,
      async () => new Response(body, { headers }), validation);
    await assert.rejects(client.get('scopes', ScopesResult, signal()), error => error.outcome === 'unknown');
    assert.equal(cancelled, true);
  } finally { clearTimeout(keepAlive); }
});
test('a mutation error response after commit preserves an uncertain outcome', async () => {
  let committed = false;
  const client = new OntologyHttp(settings('http://127.0.0.1:12345'), credentials, async () => {
    committed = true;
    return failure(401, 'unauthorized', 'response-time credential changed');
  }, validation);
  await assert.rejects(client.post('capsule', capsuleRequest, CapsuleRequest, Capsule, signal()),
    error => error.code === 'unauthorized' && error.outcome === 'unknown');
  assert.equal(committed, true);
});
test('explicit rejection exposes only sanitized code, not server details', async () => {
  const client = new OntologyHttp(settings('http://127.0.0.1:12345'), credentials,
    async () => failure(403, 'forbidden', 'private server detail'), validation);
  await assert.rejects(client.get('scopes', ScopesResult, signal()), error => error.message === 'forbidden' && error.outcome === 'rejected');
});
test('noncanonical origin and nonloopback plain HTTP are rejected before effects', () => {
  for (const origin of ['http://example.com', 'https://example.com/', 'https://user@example.com', 'https://example.com:443']) {
    assert.throws(() => new OntologyHttp(settings(origin), credentials, fetch, validation), /invalid-service-origin/);
  }
});
test('credential errors are sanitized and no request is sent', async () => {
  const client = new OntologyHttp(settings('http://127.0.0.1:12345'), { token: async () => { throw Error('private value'); } }, fetch, validation);
  await assert.rejects(client.get('scopes', ScopesResult, signal()), error => error.message === 'request-unavailable' && error.outcome === 'not-sent');
});
