import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { registerHooks, stripTypeScriptTypes } from 'node:module';
import test from 'node:test';
import { EXPECTED_LIMITS_V3 } from '../agent_protocol_v3.mjs';
import { chargeTrace, probeChannel } from '../probe_transport.mjs';

// node --test does not enable the TS enum transform used by the bound probe process.
const generated = new URL('../../../generated/typescript/', import.meta.url);
const hooks = registerHooks({
  resolve(name, context, next) {
    return next(context.parentURL?.startsWith(generated.href) ? name.replace(/\.js$/, '.ts') : name, context);
  },
  load(url, context, next) {
    if (!url.startsWith(generated.href)) return next(url, context);
    return { format: 'module', shortCircuit: true,
      source: stripTypeScriptTypes(readFileSync(new URL(url), 'utf8'), { mode: 'transform' }) };
  },
});
const runtime = await import(new URL('BaboonSharedRuntime.ts', generated));
const api = Object.assign({}, ...await Promise.all(['Operation', 'Result', 'ClientEnvelope', 'ArchiveHelpOffer', 'ServerEnvelope',
  'McpTestSnapshot', 'McpTestState', 'McpTestEvent', 'McpTestItem', 'Failure']
  .map(name => import(new URL(`chronicle/api/${name}.ts`, generated)))));
hooks.deregister();
const reply = (id, result) => runtime.encodeUeba(api.ServerEnvelope.binCodec(), new api.ServerEnvelope(id, result));

test('probe negotiates without an archive reader, then answers binary Ping and correlates out-of-order replies', async () => {
  const sent = [], channel = probeChannel(api, runtime, async bytes => { sent.push(bytes); });
  const first = randomUUID(), second = randomUUID(), ping = randomUUID();
  const hello = channel.request(first, new api.Operation_Hello([api.ClientEnvelope.BaboonDomainVersion]));
  const offer = runtime.decodeUeba(api.ArchiveHelpOffer.binCodec(), sent.shift());
  assert.equal(offer.requestId, first); assert.equal(offer.wantArchiveReader, false);
  assert.ok(offer.operation instanceof api.Operation_Hello);
  const next = channel.request(second, new api.Operation_McpTestTools());
  const request = runtime.decodeUeba(api.ClientEnvelope.binCodec(), sent.shift());
  assert.equal(request.requestId, second); assert.ok(request.operation instanceof api.Operation_McpTestTools);
  const pong = runtime.decodeUeba(api.ClientEnvelope.binCodec(), channel.receive(reply(ping, new api.Result_Ping('nonce-🟡'))));
  assert.equal(pong.requestId, ping); assert.ok(pong.operation instanceof api.Operation_Pong);
  assert.equal(pong.operation.nonce, 'nonce-🟡');
  channel.receive(reply(second, new api.Result_Pong('second')));
  channel.receive(reply(first, new api.Result_Pong('first')));
  assert.equal((await next).result.nonce, 'second'); assert.equal((await hello).result.nonce, 'first');
});

test('probe bounds complete UEBA messages, not the size of their escaped JSON projections', async () => {
  const id = randomUUID(), channel = probeChannel(api, runtime, async () => {});
  const oversized = '"'.repeat(EXPECTED_LIMITS_V3.pageBytes);
  const overhead = reply(id, new api.Result_Pong(oversized)).length - oversized.length;
  const nonce = oversized.slice(overhead);
  const bytes = reply(id, new api.Result_Pong(nonce));
  assert.equal(bytes.length, EXPECTED_LIMITS_V3.pageBytes);
  const pending = channel.request(id, new api.Operation_Ping(nonce));
  channel.receive(bytes);
  assert.equal((await pending).result.nonce, nonce);
  assert.throws(() => channel.receive(reply(id, new api.Result_Pong(nonce + 'x'))));
});

test('trace charges complete one-event envelopes at capture time regardless of paging or later failure', () => {
  const instance = randomUUID(), run = randomUUID();
  const first = new api.McpTestEvent(1n, '2026-01-01T00:00:00Z', new api.McpTestItem_Response(0, 2, '"'.repeat(1024)));
  const second = new api.McpTestEvent(2n, '2026-01-01T00:00:00.123456Z', new api.McpTestItem_Response(1, 2, '🤔'));
  function captured(event) {
    const snapshot = new api.McpTestSnapshot(instance, run, 'Running', event.observedAt, [event], 0n, false, undefined);
    return reply(randomUUID(), new api.Result_McpTestRun(snapshot)).byteLength;
  }
  const received = new api.McpTestSnapshot(instance, run, 'Failed', '2026-01-01T00:00:06.111222333Z',
    [first, second], 2n, false, new api.Failure('synthetic-failure', 'after capture'));
  const cost = captured(first) + captured(second);
  const limits = { pageBytes: EXPECTED_LIMITS_V3.pageBytes, maximumTraceBytes: cost };
  assert.equal(chargeTrace(api, runtime, received, 0, limits), cost);
  const prefix = chargeTrace(api, runtime, received.with({ events: [first], hasMore: true }), 0, limits);
  const tail = received.with({ events: [second] });
  assert.equal(chargeTrace(api, runtime, tail, prefix, limits), cost);
  assert.throws(() => chargeTrace(api, runtime, tail, prefix, { ...limits, maximumTraceBytes: cost - 1 }));
});

test('text, JSON bytes and trailing data abort pending RPCs and forbid further sends', async () => {
  const id = randomUUID(), old = JSON.stringify({ requestId: id, result: { Pong: { nonce: 'one' } } });
  const valid = reply(id, new api.Result_Pong('one'));
  for (const bad of [old, Buffer.from(old), Buffer.concat([valid, Buffer.of(0)])]) {
    const sent = [], channel = probeChannel(api, runtime, async bytes => { sent.push(bytes); });
    const pending = channel.request(id, new api.Operation_Ping('one'));
    assert.throws(() => channel.receive(bad));
    await assert.rejects(pending);
    await assert.rejects(channel.request(randomUUID(), new api.Operation_Ping('another')));
    assert.equal(sent.length, 1);
  }
});
