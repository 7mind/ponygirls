// The manifest and the id of its space against the cases every reader of the format shares, and the bounds that no
// document of the cases states.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { inspect } from 'node:util';
import {
  manifestDocument, manifestId, parseManifest, spaceDescriptor, spaceId, validateManifest, MAX_DIMENSIONS, MAX_MANIFEST_BYTES,
  MAX_MANIFEST_NAME_UNITS, MAX_MANIFEST_PREFIX_UNITS, MAX_MATRYOSHKA_WIDTHS, MAX_NATIVE_DIMENSIONS,
  type EmbeddingManifest, type EmbeddingSpace, type ManifestDetails, type ManifestFault,
} from '../src/index.ts';
import { JsonNumber, JsonObject, readJson, type JsonValue } from '../src/embedding/json.ts';
import { thrownBy } from './embedding-support.ts';

// The flake check names the file; in a checkout it is where the Scala test reads it.
const CASES_PATH = process.env['EMBEDDING_MANIFEST_CASES']
  ?? fileURLToPath(new URL('../../../../../shared/retrieval-core/src/test/resources/embedding-manifest-cases.json', import.meta.url));
/** A text of a document that is long enough to be recognised in a message. */
const RECOGNISABLE_UNITS = 12;

interface Case { readonly name: string; readonly document: JsonValue; readonly id: string | null }

function memberOf(value: JsonValue, name: string): JsonValue {
  assert.ok(value instanceof JsonObject);
  const member = value.members.get(name);
  assert.ok(member !== undefined, `no member ${name}`);
  return member;
}

function textOf(value: JsonValue): string {
  assert.ok(typeof value === 'string');
  return value;
}

function listed(cases: JsonValue, member: 'valid' | 'refused'): Case[] {
  const entries = memberOf(cases, member);
  assert.ok(Array.isArray(entries));
  return (entries as readonly JsonValue[]).map((entry) => ({
    name: textOf(memberOf(entry, 'name')),
    document: memberOf(entry, 'document'),
    id: member === 'valid' ? textOf(memberOf(entry, 'id')) : null,
  }));
}

/** A document as text, every number as the cases write it. */
function written(value: JsonValue): string {
  if (value instanceof JsonNumber) return value.source;
  if (value instanceof JsonObject) return `{${[...value.members].map(([name, member]) => `${JSON.stringify(name)}:${written(member)}`).join(',')}}`;
  if (Array.isArray(value)) return `[${(value as readonly JsonValue[]).map(written).join(',')}]`;
  return JSON.stringify(value);
}

function textsOf(value: JsonValue): string[] {
  if (typeof value === 'string') return [value];
  if (value instanceof JsonObject) return [...value.members.values()].flatMap(textsOf);
  if (Array.isArray(value)) return (value as readonly JsonValue[]).flatMap(textsOf);
  return [];
}

function refusalOf(call: () => unknown): ManifestFault {
  const failure = thrownBy(call);
  assert.equal(failure.kind, 'manifest');
  return failure.kind === 'manifest' ? failure.fault : assert.fail();
}

const reading = readJson(readFileSync(CASES_PATH, 'utf8'));
assert.ok(reading.kind === 'value');
const VALID = listed(reading.value, 'valid');
const REFUSED = listed(reading.value, 'refused');

function firstCase(): Case {
  const [first] = VALID;
  assert.ok(first !== undefined);
  return first;
}
/** The first valid case: the space the services embed with today, as a service reports it. */
const TODAY = parseManifest(written(firstCase().document));
function detailsOf(manifest: EmbeddingManifest): ManifestDetails {
  assert.ok(manifest.details !== null);
  return manifest.details;
}
const withSpace = (changes: Partial<EmbeddingSpace>): EmbeddingManifest => ({ space: { ...TODAY.space, ...changes }, details: TODAY.details });
const withDetails = (changes: Partial<ManifestDetails>): EmbeddingManifest => ({ space: TODAY.space, details: { ...detailsOf(TODAY), ...changes } });

test('every valid document of the shared cases gives its manifest, whose id is the id the cases state', () => {
  assert.ok(VALID.length > 0);
  for (const { name, document, id } of VALID) {
    const manifest = parseManifest(written(document));
    assert.equal(manifestId(manifest), id, name);
    assert.equal(spaceId(manifest.space), id, name);
    assert.deepEqual(parseManifest(manifestDocument(manifest)), manifest, name);
  }
});

test('every refused document of the shared cases is refused, and the refusal holds none of its text', () => {
  assert.ok(REFUSED.length > 0);
  for (const { name, document } of REFUSED) {
    let thrown: unknown;
    try { parseManifest(written(document)); } catch (error) { thrown = error; }
    assert.ok(thrown instanceof Error, name);
    refusalOf(() => { throw thrown; });
    const shown = `${inspect(thrown, { depth: null, showHidden: true })}\n${String(thrown.stack)}`;
    for (const text of textsOf(document).filter((text) => text.length > RECOGNISABLE_UNITS)) assert.ok(!shown.includes(text), name);
  }
});

test('the manifest a running service reported on 2026-12-05 has the id that the service sent as its stamp', () => {
  const space: EmbeddingSpace = {
    model: 'google/embeddinggemma-2',
    revision: '914f7f89142e33e77833254d9c9b90c3cef7303b:vllm-0.32.0:bf16:text-only:8192:mean:768',
    dimensions: 768,
    sendDimensions: false,
    queryPrefix: 'task: search result | query: ',
    documentPrefix: 'title: none | text: ',
    normalization: 'cosine',
  };
  assert.equal(spaceId(space), 'dd7f554c00b0b4e81b7bd053acd393da715d046892b5e130c4b224b9439f26be');
});

test('the text an id is the hash of has only the escapes JSON requires', () => {
  const space: EmbeddingSpace = { model: 'm\u00e4', revision: 'r', dimensions: 8, sendDimensions: true, queryPrefix: 'q\t"\\\n\u0001\u2028', documentPrefix: 'd\u6587', normalization: 'cosine' };
  assert.equal(spaceDescriptor(space), '["embedding-space-v2","m\u00e4","r",8,true,"q\\t\\"\\\\\\n\\u0001\u2028","d\u6587","cosine"]');
});

test('details take no part in the id of a manifest; every member of the space does', () => {
  const id = manifestId(TODAY);
  assert.equal(manifestId({ space: TODAY.space, details: null }), id);
  assert.equal(manifestId(withDetails({ runtime: 'another runtime', weights: 'b'.repeat(64) })), id);
  const changed: Partial<EmbeddingSpace>[] = [
    { model: `${TODAY.space.model}x` }, { revision: `${TODAY.space.revision}x` }, { dimensions: 256 }, { sendDimensions: true },
    { queryPrefix: '' }, { documentPrefix: '' }, { normalization: 'none' },
  ];
  for (const changes of changed) assert.notEqual(manifestId(withSpace(changes)), id, inspect(changes));
});

test('a document is written with its members in their order, details last and absent when there are none', () => {
  const members = (document: string): string[] => Object.keys(JSON.parse(document) as object);
  const identity = ['format', 'model', 'revision', 'dimensions', 'sendDimensions', 'queryPrefix', 'documentPrefix', 'normalization'];
  assert.deepEqual(members(manifestDocument(TODAY)), [...identity, 'details']);
  assert.deepEqual(members(manifestDocument({ space: TODAY.space, details: null })), identity);
});

test('a text beyond the bound of a document and a text that is no JSON are refused', () => {
  const document = manifestDocument(TODAY);
  assert.equal(refusalOf(() => parseManifest(document + ' '.repeat(MAX_MANIFEST_BYTES))), 'too-large');
  assert.equal(refusalOf(() => parseManifest(document + ' '.repeat(MAX_MANIFEST_BYTES + 1 - document.length))), 'too-large');
  assert.deepEqual(parseManifest(document + ' '.repeat(MAX_MANIFEST_BYTES - document.length)), TODAY);
  assert.equal(refusalOf(() => parseManifest('{')), 'not-json');
  assert.equal(refusalOf(() => parseManifest('')), 'not-json');
  assert.deepEqual(parseManifest(JSON.stringify(JSON.parse(document), null, 2)), TODAY);
});

test('a whole number is one that is written in digits only and fits 32 bits', () => {
  const stating = (dimensions: string): string => manifestDocument({ space: TODAY.space, details: null }).replace('"dimensions":768', `"dimensions":${dimensions}`);
  assert.equal(parseManifest(stating('768')).space.dimensions, 768);
  for (const dimensions of ['768.0', '7.68e2', '768e0', '-768', '"768"', 'true', 'null', '2147483648']) {
    assert.equal(refusalOf(() => parseManifest(stating(dimensions))), 'not-a-whole-number', dimensions);
  }
  // Of a member that is written twice the last one is held, as it is written.
  assert.equal(parseManifest(stating('768.0,"dimensions":768')).space.dimensions, 768);
  assert.equal(refusalOf(() => parseManifest(stating('768,"dimensions":768.0'))), 'not-a-whole-number');
  assert.equal(refusalOf(() => parseManifest(stating('0'))), 'space');
  assert.equal(refusalOf(() => parseManifest(stating(String(MAX_DIMENSIONS + 1)))), 'space');
});

test('the bounds of a manifest that no document of the cases states are refused', () => {
  validateManifest(TODAY);
  assert.equal(refusalOf(() => validateManifest(withSpace({ model: 'm'.repeat(MAX_MANIFEST_NAME_UNITS + 1) }))), 'name-too-long');
  assert.equal(refusalOf(() => validateManifest(withSpace({ revision: 'r'.repeat(MAX_MANIFEST_NAME_UNITS + 1) }))), 'name-too-long');
  assert.equal(refusalOf(() => validateManifest(withSpace({ documentPrefix: 'p'.repeat(MAX_MANIFEST_PREFIX_UNITS + 1) }))), 'prefix-too-long');
  assert.equal(refusalOf(() => validateManifest(withDetails({ maxInputTokens: 0 }))), 'input-tokens');
  assert.equal(refusalOf(() => validateManifest(withDetails({ name: '' }))), 'detail-text');
  assert.equal(refusalOf(() => validateManifest(withDetails({ nativeDimensions: MAX_NATIVE_DIMENSIONS + 1, matryoshka: [] }))), 'native-dimensions');
  const widths = Array.from({ length: MAX_MATRYOSHKA_WIDTHS + 1 }, (_unused, place) => place + 1);
  assert.equal(refusalOf(() => validateManifest(withDetails({ matryoshka: widths }))), 'widths');
  validateManifest(withDetails({ matryoshka: [...widths.slice(0, MAX_MATRYOSHKA_WIDTHS - 1), 768] }));
});

test('the length of a name is counted in UTF-16 units, as the reference counts it', () => {
  // U+1F600 is two units: 256 of them are a model name of exactly the bound.
  validateManifest(withSpace({ model: '😀'.repeat(MAX_MANIFEST_NAME_UNITS / 2) }));
  assert.equal(refusalOf(() => validateManifest(withSpace({ model: `${'😀'.repeat(MAX_MANIFEST_NAME_UNITS / 2)}m` }))), 'name-too-long');
});

test('a text that UTF-8 cannot encode is refused: its id is the id of another text', () => {
  const unpaired = withSpace({ queryPrefix: 'q\ud800' });
  assert.equal(manifestId(unpaired), manifestId(withSpace({ queryPrefix: 'q?' })));
  assert.equal(refusalOf(() => validateManifest(unpaired)), 'not-encodable');
  assert.equal(refusalOf(() => validateManifest(withDetails({ runtime: 'r\udfff' }))), 'not-encodable');
  validateManifest(withSpace({ queryPrefix: 'q\ud83d\ude00' }));
});

test('a manifest whose document is beyond the bound is refused, so that every valid manifest can be written and read back', () => {
  // A control character is six bytes of a document: both prefixes and the four texts of the details at their
  // greatest lengths are within every other bound and beyond this one.
  const controls = '\u0001'.repeat(MAX_MANIFEST_PREFIX_UNITS);
  const names = '\u0001'.repeat(MAX_MANIFEST_NAME_UNITS);
  const wide: EmbeddingManifest = { space: { ...TODAY.space, queryPrefix: controls, documentPrefix: controls }, details: { ...detailsOf(TODAY), name: names, runtime: names, dtype: names, pooling: names } };
  assert.ok(Buffer.byteLength(manifestDocument(wide), 'utf8') > MAX_MANIFEST_BYTES);
  assert.equal(refusalOf(() => validateManifest(wide)), 'too-large');
  const within = withSpace({ queryPrefix: 'q'.repeat(MAX_MANIFEST_PREFIX_UNITS), documentPrefix: 'd'.repeat(MAX_MANIFEST_PREFIX_UNITS) });
  validateManifest(within);
  assert.deepEqual(parseManifest(manifestDocument(within)), within);
});
