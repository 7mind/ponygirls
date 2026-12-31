import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { BaboonCodecContext, decodeUeba, encodeUeba } from '../target/codec-js/generated/typescript/BaboonSharedRuntime.js';
import { ArchiveHelpOffer, LoginRequest, RawFileInfo } from '../target/codec-js/generated/typescript/chronicle/api/index.js';
import { ClientEnvelope, ClientEnvelope_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/ClientEnvelope.js';
import { ArchiveHelpOffer_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/ArchiveHelpOffer.js';
import { Result_HelloWithArchiveReader } from '../target/codec-js/generated/typescript/chronicle/api/Result.js';
import { ServerEnvelope_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/ServerEnvelope.js';
import { IngestRequest_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/IngestRequest.js';
import { CollectorProgressUpdate_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/CollectorProgressUpdate.js';
import { UploadOpen_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/UploadOpen.js';
import { UploadPart_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/UploadPart.js';
import { UploadState_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/UploadState.js';
import { RawManifest_JsonCodec } from '../target/codec-js/generated/typescript/chronicle/api/RawManifest.js';
const ctx = BaboonCodecContext.Default;
const fixture = name => JSON.stringify(JSON.parse(readFileSync(new URL(`../server/src/test/fixtures/${name}.json`, import.meta.url), 'utf8')));
const apiVersion = ClientEnvelope.BaboonDomainVersion;
assert.deepEqual(readdirSync(new URL('../models/', import.meta.url)).filter(name => name.endsWith('.baboon')), ['chronicle.baboon']);
assert.equal(readdirSync(new URL('../generated/typescript/chronicle/api/', import.meta.url)).some(name => /^v\d|^from_/.test(name)), false);
let fixtureGroups = 0;
const checkList = (name, codec) => {
  const golden = fixture(name), decoded = JSON.parse(golden).map(value => codec.decode(ctx, value));
  assert.equal(JSON.stringify(decoded.map(value => codec.encode(ctx, value))), golden, `${name} golden bytes`);
  for (const value of decoded) checkFrame(value);
  fixtureGroups++;
  return decoded;
};
function checkFrame(value) {
  const codec = value.constructor.binCodec(), frame = encodeUeba(codec, value);
  assert.deepEqual(decodeUeba(codec, frame), value);
  assert.throws(() => decodeUeba(codec, frame.subarray(0, -1)));
  assert.throws(() => decodeUeba(codec, Buffer.concat([frame, Buffer.of(0)])));
}
for (const [name, codec] of [
  ['client', ClientEnvelope_JsonCodec.instance],
  ['server', ServerEnvelope_JsonCodec.instance],
  ['ingest', IngestRequest_JsonCodec.instance],
  ['historian-ingest', IngestRequest_JsonCodec.instance],
  ['progress', CollectorProgressUpdate_JsonCodec.instance],
]) {
  const golden = fixture(name);
  const value = codec.decode(ctx, JSON.parse(golden));
  assert.equal(JSON.stringify(codec.encode(ctx, value)), golden, `${name} golden bytes`);
  checkFrame(value);
  fixtureGroups++;
}
// Historical golden files are immutable evidence; exercise only shapes present in the sole current API.
for (const prefix of ['api14', 'api16', 'api17', 'api18', 'api19', 'archive-search']) {
  for (const [suffix, codec] of [['clients', ClientEnvelope_JsonCodec.instance], ['results', ServerEnvelope_JsonCodec.instance]]) {
    const decoded = checkList(`${prefix}-${suffix}`, codec);
    if (prefix === 'api18') assert.deepEqual(decoded.map(value => suffix === 'clients' ? value.operation.query.preferRelevance : value.result.result.relevanceOrdered), [false, true]);
  }
}
for (const [name, codec] of [
  ['upload-open', UploadOpen_JsonCodec.instance],
  ['upload-part', UploadPart_JsonCodec.instance],
  ['upload-state', UploadState_JsonCodec.instance],
  ['raw-manifest', RawManifest_JsonCodec.instance],
  ['activity-claim-order', ServerEnvelope_JsonCodec.instance],
]) checkList(name, codec);
// An offer and an ordinary request share fields, but a plain envelope is never a full binary offer.
{
  const offers = JSON.parse(readFileSync(new URL('../server/src/test/fixtures/archive-reader-help.json', import.meta.url), 'utf8'));
  for (const offer of offers.offers) {
    const wire = JSON.stringify(offer), decoded = ArchiveHelpOffer_JsonCodec.instance.decode(ctx, offer);
    assert.equal(JSON.stringify(ArchiveHelpOffer_JsonCodec.instance.encode(ctx, decoded)), wire, 'offer golden bytes');
    checkFrame(decoded);
    const old = ClientEnvelope_JsonCodec.instance.decode(ctx, offer);
    assert.throws(() => decodeUeba(ArchiveHelpOffer.binCodec(), encodeUeba(ClientEnvelope.binCodec(), old)));
    assert.throws(() => decodeUeba(ClientEnvelope.binCodec(), encodeUeba(ArchiveHelpOffer.binCodec(), decoded)));
    assert.equal(old.requestId, decoded.requestId);
    assert.equal(JSON.stringify(ClientEnvelope_JsonCodec.instance.encode(ctx, old)), JSON.stringify({ requestId: offer.requestId, operation: offer.operation }));
    fixtureGroups++;
  }
  const missing = ArchiveHelpOffer_JsonCodec.instance.decode(ctx, offers.plain);
  assert.notEqual(missing.wantArchiveReader, true);
  assert.throws(() => encodeUeba(ArchiveHelpOffer.binCodec(), missing));
  const readers = [];
  for (const result of offers.results) {
    const decoded = ServerEnvelope_JsonCodec.instance.decode(ctx, result);
    assert.equal(JSON.stringify(ServerEnvelope_JsonCodec.instance.encode(ctx, decoded)), JSON.stringify(result), 'enriched result golden bytes');
    checkFrame(decoded);
    assert.ok(decoded.result instanceof Result_HelloWithArchiveReader);
    readers.push(decoded.result.archiveReader);
    fixtureGroups++;
  }
  assert.deepEqual(readers, ['shared', 'a-future-reader']);
}
// TextEncoder and DataView otherwise silently change the request before it reaches the server.
checkFrame(new LoginRequest('\uFEFFα', '𐐷'));
assert.throws(() => encodeUeba(LoginRequest.binCodec(), new LoginRequest('reader', '\ud800')));
assert.throws(() => encodeUeba(RawFileInfo.binCodec(), new RawFileInfo(2 ** 32, 'f', 'digest', 0n)));
assert.throws(() => encodeUeba(RawFileInfo.binCodec(), new RawFileInfo(0, 'f', 'digest', 2n ** 63n)));
for (const invalid of [[0, 0x80, 0, 0], [0, 1, 0xff, 0], [0, 0xff, 0xff, 0xff, 0xff, 7]]) {
  assert.throws(() => decodeUeba(LoginRequest.binCodec(), Uint8Array.from(invalid)));
}
console.log(`${fixtureGroups} generated TypeScript fixture groups passed; 1 API version (${apiVersion}); no conversion chain`);
