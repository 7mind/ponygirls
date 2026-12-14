import { test } from 'node:test';
import assert from 'node:assert/strict';
import { baboonProtocol } from '../src/transport/baboon.ts';
import { BaboonCodecContext } from '../../generated/typescript/BaboonSharedRuntime.ts';
import { ClientEnvelope, ClientEnvelope_JsonCodec } from '../../generated/typescript/chronicle/api/ClientEnvelope.ts';
import { ArchiveHelpOffer_JsonCodec } from '../../generated/typescript/chronicle/api/ArchiveHelpOffer.ts';
import { ServerEnvelope, ServerEnvelope_JsonCodec } from '../../generated/typescript/chronicle/api/ServerEnvelope.ts';
import { Result_Hello, Result_HelloWithArchiveReader, Result_Pong, Result_Ping, Result_Search, Result_Archive } from '../../generated/typescript/chronicle/api/Result.ts';
import { Operation_Hello, Operation_Pong } from '../../generated/typescript/chronicle/api/Operation.ts';
import { VersionInfo } from '../../generated/typescript/chronicle/api/VersionInfo.ts';
import { UserInfo } from '../../generated/typescript/chronicle/api/UserInfo.ts';
import { Scope } from '../../generated/typescript/chronicle/api/Scope.ts';
import { SearchResult } from '../../generated/typescript/chronicle/api/SearchResult.ts';
import { SearchCountScope } from '../../generated/typescript/chronicle/api/SearchCountScope.ts';
import { ArchiveResult } from '../../generated/typescript/chronicle/api/ArchiveResult.ts';
import { ArchiveTextScope } from '../../generated/typescript/chronicle/api/ArchiveTextScope.ts';
const ctx = BaboonCodecContext.Default;
const frame = (id: string, result: ConstructorParameters<typeof ServerEnvelope>[1]) => JSON.stringify(ServerEnvelope_JsonCodec.instance.encode(ctx, new ServerEnvelope(id, result)));
test('BG: actual generated Hello negotiation, per-request client nonce matching, server Ping correlation', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  assert.ok(hello.operation instanceof Operation_Hello); assert.deepEqual(hello.operation.versions, [ClientEnvelope.BaboonDomainVersion]);
  assert.deepEqual(adapter.decode(frame(hello.requestId, new Result_Hello(new VersionInfo(ClientEnvelope.BaboonDomainVersion, ClientEnvelope.BaboonDomainVersion, [ClientEnvelope.BaboonDomainVersion]), new UserInfo('a', 'alice', [Scope.Read])))), { kind: 'negotiated' });
  const ping = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.ping('nonce', 123)));
  assert.deepEqual(adapter.decode(frame(ping.requestId, new Result_Pong('nonce'))), { kind: 'pong', nonce: 'nonce', at: 123 });
  const serverId = '00000000-0000-4000-8000-000000000003';
  const event = adapter.decode(frame(serverId, new Result_Ping('server-nonce')));
  assert.equal(event.kind, 'ping');
  const pong = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.pong(serverId, 'server-nonce', 0)));
  assert.equal(pong.requestId, serverId); assert.ok(pong.operation instanceof Operation_Pong); assert.equal(pong.operation.nonce, 'server-nonce');
});
test('BG: candidate-window count metadata is validated before a search response can render', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const id = '00000000-0000-4000-8000-000000000002';
  for (const result of [
    new SearchResult([], 1, SearchCountScope.CandidateWindow, undefined),
    new SearchResult([], 1, SearchCountScope.CandidateWindow, 0),
    new SearchResult([], 1001, SearchCountScope.CandidateWindow, 1000),
    new SearchResult([], 1, SearchCountScope.ExactMatches, 1000),
  ]) assert.throws(() => adapter.decode(frame(id, new Result_Search(result))), /search count metadata/i);
  assert.equal(adapter.decode(frame(id, new Result_Search(new SearchResult([], 1, SearchCountScope.CandidateWindow, 1000)))).kind, 'reply');
  assert.equal(adapter.decode(frame(id, new Result_Search(new SearchResult([], 1, SearchCountScope.ExactMatches, undefined)))).kind, 'reply');
});
test('BG: the current dashboard rejects an older-only server', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  assert.deepEqual(adapter.decode(frame(hello.requestId, new Result_Hello(new VersionInfo('1.4.0', '1.0.0', ['1.4.0', '1.3.0', '1.2.0', '1.1.0', '1.0.0']), new UserInfo('a', 'alice', [Scope.Read])))), { kind: 'stop', reason: 'update-required', message: 'The server no longer supports this dashboard. Reload to update.' });
});
test('BG: the current dashboard rejects the immediately removed API', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  assert.deepEqual(adapter.decode(frame(hello.requestId, new Result_Hello(new VersionInfo('1.8.0', '1.8.0', ['1.8.0']), new UserInfo('a', 'alice', [Scope.Read])))), { kind: 'stop', reason: 'update-required', message: 'The server no longer supports this dashboard. Reload to update.' });
});
test('BG: version rejection is terminal and generated ADT payloads are never flattened', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  const event = adapter.decode(frame(hello.requestId, new Result_Hello(new VersionInfo('2.0.0', '2.0.0', ['2.0.0']), new UserInfo('a', 'alice', [Scope.Read]))));
  assert.equal(event.kind, 'stop'); if (event.kind === 'stop') assert.equal(event.reason, 'update-required');
  assert.throws(() => adapter.decode(JSON.stringify({ requestId: hello.requestId, result: { kind: 'Search', result: {} } })));
});
test('BG specified: Archive ANN chunks-per-operand metadata never caps total rows or loses i64 precision', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001'), id = '00000000-0000-4000-8000-000000000002';
  for (const result of [
    new ArchiveResult([], 1n, undefined, ArchiveTextScope.BoundedCandidateSets, undefined, false),
    new ArchiveResult([], 1n, undefined, ArchiveTextScope.BoundedCandidateSets, 0, false),
    new ArchiveResult([], 1n, undefined, ArchiveTextScope.ExactLexical, 1000, false),
  ]) assert.throws(() => adapter.decode(frame(id, new Result_Archive(result))), /candidate-set metadata/);
  const event = adapter.decode(frame(id, new Result_Archive(new ArchiveResult([], 9007199254740993n, undefined, ArchiveTextScope.BoundedCandidateSets, 1000, false))));
  assert.equal(event.kind, 'reply');
  if (event.kind !== 'reply' || !(event.result instanceof Result_Archive)) throw new Error('Expected typed Archive reply');
  assert.equal(event.result.result.total, 9007199254740993n);
  assert.equal(event.result.result.annChunkLimitPerOperand, 1000);
});
test('BG specified: an Archive frame is admitted only with a present boolean relevance-order flag', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001'), id = '00000000-0000-4000-8000-000000000002';
  const archiveFrame = (relevanceOrdered: boolean) => JSON.parse(frame(id, new Result_Archive(new ArchiveResult([], 1n, undefined, ArchiveTextScope.ExactLexical, undefined, relevanceOrdered)))) as { result: { Archive: { result: Record<string, unknown> } } };
  for (const malformed of [undefined, null, 'true', 1]) {
    const wire = archiveFrame(false);
    if (malformed === undefined) delete wire.result.Archive.result.relevanceOrdered; else wire.result.Archive.result.relevanceOrdered = malformed;
    assert.throws(() => adapter.decode(JSON.stringify(wire)), /relevance-order metadata/, `malformed relevanceOrdered ${JSON.stringify(malformed) ?? 'missing'} was admitted`);
  }
  for (const relevanceOrdered of [true, false]) {
    const event = adapter.decode(JSON.stringify(archiveFrame(relevanceOrdered)));
    if (event.kind !== 'reply' || !(event.result instanceof Result_Archive)) throw new Error('Expected typed Archive reply');
    assert.equal(event.result.result.relevanceOrdered, relevanceOrdered);
  }
});
const current = new VersionInfo(ClientEnvelope.BaboonDomainVersion, ClientEnvelope.BaboonDomainVersion, [ClientEnvelope.BaboonDomainVersion]);
const alice = new UserInfo('a', 'alice', [Scope.Read]);
test('BG: the Hello asks which Archive reader serves, and the unchanged request decoder reads it as the same Hello', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const wire = JSON.parse(adapter.hello());
  const offer = ArchiveHelpOffer_JsonCodec.instance.decode(ctx, wire);
  assert.equal(offer.wantArchiveReader, true);
  const old = ClientEnvelope_JsonCodec.instance.decode(ctx, wire);
  assert.equal(old.requestId, offer.requestId); assert.ok(old.operation instanceof Operation_Hello);
  assert.deepEqual(old.operation.versions, [ClientEnvelope.BaboonDomainVersion]);
});
for (const word of ['legacy', 'shared'] as const) test(`BG: an enriched Hello naming the ${word} reader negotiates with that reader, under the checks of the ordinary Hello`, () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  assert.throws(() => adapter.decode(frame('00000000-0000-4000-8000-0000000000ff', new Result_HelloWithArchiveReader(current, alice, word))), /Unsolicited Hello/);
  assert.deepEqual(adapter.decode(frame(hello.requestId, new Result_HelloWithArchiveReader(current, alice, word))), { kind: 'negotiated', archiveReader: word });
  assert.throws(() => adapter.decode(frame(hello.requestId, new Result_HelloWithArchiveReader(current, alice, word))), /Unsolicited Hello/);
});
test('BG: an enriched Hello naming a reader this dashboard does not know negotiates as the ordinary Hello does', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  assert.deepEqual(adapter.decode(frame(hello.requestId, new Result_HelloWithArchiveReader(current, alice, 'a-future-reader'))), { kind: 'negotiated' });
});
test('BG: an enriched Hello of a server that does not speak the version stops as the ordinary Hello does', () => {
  const adapter = baboonProtocol(() => '00000000-0000-4000-8000-000000000001');
  const hello = ClientEnvelope_JsonCodec.instance.decode(ctx, JSON.parse(adapter.hello()));
  assert.deepEqual(adapter.decode(frame(hello.requestId, new Result_HelloWithArchiveReader(new VersionInfo('2.0.0', '2.0.0', ['2.0.0']), alice, 'shared'))), { kind: 'stop', reason: 'update-required', message: 'The server no longer supports this dashboard. Reload to update.' });
});
