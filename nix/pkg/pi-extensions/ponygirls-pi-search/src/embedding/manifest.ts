import { Buffer } from 'node:buffer';
import { EmbeddingError, type ManifestFault } from './errors.ts';
import { JsonNumber, JsonObject, readJson, type JsonValue } from './json.ts';
import { spaceId, spaceUsable, type EmbeddingSpace } from './space.ts';

/** What a manifest's publisher says of the model beside its identity. It takes no part in the manifest's id. */
export interface ManifestDetails {
  readonly name: string;
  /** The SHA-256 of the publisher's list of the weight files, in 64 lowercase hexadecimal digits. */
  readonly weights: string;
  readonly runtime: string;
  readonly dtype: string;
  readonly pooling: string;
  readonly maxInputTokens: number;
  /** The width the model computes. */
  readonly nativeDimensions: number;
  /** The widths the model was trained to be cut to. */
  readonly matryoshka: readonly number[];
}

/** What an embedding service serves. `details` is null exactly for an identity that a configuration declares. */
export interface EmbeddingManifest {
  readonly space: EmbeddingSpace;
  readonly details: ManifestDetails | null;
}

export const MANIFEST_FORMAT = 'embedding-manifest-v1';
/** The most bytes of a manifest's document as UTF-8. */
export const MAX_MANIFEST_BYTES = 16384;
export const MAX_MANIFEST_NAME_UNITS = 512;
export const MAX_MANIFEST_PREFIX_UNITS = 1024;
export const MAX_NATIVE_DIMENSIONS = 65536;
export const MAX_MATRYOSHKA_WIDTHS = 32;

// The reference reads a whole number into a 32-bit signed integer.
const MAX_WHOLE_NUMBER = 2147483647;
const DIGITS_ONLY = /^[0-9]+$/;
const SHA256_DIGITS = /^[0-9a-f]{64}$/;
// JSON writers differ in whether they escape U+007F to U+009F, so no text of a manifest holds one.
const DELETE_OR_C1_CONTROL = /[\u007f-\u009f]/;
const IDENTITY_MEMBERS = ['format', 'model', 'revision', 'dimensions', 'sendDimensions', 'queryPrefix', 'documentPrefix', 'normalization'] as const;
const DETAILS_MEMBER = 'details';
const DETAIL_MEMBERS = ['name', 'weights', 'runtime', 'dtype', 'pooling', 'maxInputTokens', 'nativeDimensions', 'matryoshka'] as const;

function refuse(fault: ManifestFault): never {
  throw new EmbeddingError({ kind: 'manifest', fault });
}

function check(holds: boolean, fault: ManifestFault): void {
  if (!holds) refuse(fault);
}

/** A copy of a manifest that nothing can change afterwards, whatever becomes of the manifest it was taken from. */
export function manifestSnapshot(manifest: EmbeddingManifest): EmbeddingManifest {
  const { space, details } = manifest;
  return Object.freeze({
    space: Object.freeze({
      model: space.model, revision: space.revision, dimensions: space.dimensions, sendDimensions: space.sendDimensions,
      queryPrefix: space.queryPrefix, documentPrefix: space.documentPrefix, normalization: space.normalization,
    }),
    details: details === null ? null : Object.freeze({
      name: details.name, weights: details.weights, runtime: details.runtime, dtype: details.dtype, pooling: details.pooling,
      maxInputTokens: details.maxInputTokens, nativeDimensions: details.nativeDimensions, matryoshka: Object.freeze([...details.matryoshka]),
    }),
  });
}

export function manifestId(manifest: EmbeddingManifest): string {
  return spaceId(manifest.space);
}

/** The document of a manifest: compact, members in the format's order, `details` absent when there are none. */
export function manifestDocument(manifest: EmbeddingManifest): string {
  const { space, details } = manifest;
  const identity = {
    format: MANIFEST_FORMAT, model: space.model, revision: space.revision, dimensions: space.dimensions,
    sendDimensions: space.sendDimensions, queryPrefix: space.queryPrefix, documentPrefix: space.documentPrefix,
    normalization: space.normalization,
  };
  if (details === null) return JSON.stringify(identity);
  return JSON.stringify({
    ...identity,
    details: {
      name: details.name, weights: details.weights, runtime: details.runtime, dtype: details.dtype, pooling: details.pooling,
      maxInputTokens: details.maxInputTokens, nativeDimensions: details.nativeDimensions, matryoshka: details.matryoshka,
    },
  });
}

function wholeWithin(value: number, minimum: number, maximum: number): boolean {
  return Number.isInteger(value) && value >= minimum && value <= maximum;
}

/** Passes for a manifest within its bounds, else throws the `manifest` failure. */
export function validateManifest(manifest: EmbeddingManifest): void {
  const { space, details } = manifest;
  check(spaceUsable(space), 'space');
  check(space.model.length <= MAX_MANIFEST_NAME_UNITS && space.revision.length <= MAX_MANIFEST_NAME_UNITS, 'name-too-long');
  check(space.queryPrefix.length <= MAX_MANIFEST_PREFIX_UNITS && space.documentPrefix.length <= MAX_MANIFEST_PREFIX_UNITS, 'prefix-too-long');
  const detailTexts = details === null ? [] : [details.name, details.weights, details.runtime, details.dtype, details.pooling];
  const texts = [space.model, space.revision, space.queryPrefix, space.documentPrefix, ...detailTexts];
  check(texts.every((text) => !DELETE_OR_C1_CONTROL.test(text)), 'control-character');
  check(texts.every((text) => text.isWellFormed()), 'not-encodable');
  if (details !== null) {
    check([details.name, details.runtime, details.dtype, details.pooling].every((text) => text.length > 0 && text.length <= MAX_MANIFEST_NAME_UNITS), 'detail-text');
    check(SHA256_DIGITS.test(details.weights), 'weights');
    check(wholeWithin(details.maxInputTokens, 1, MAX_WHOLE_NUMBER), 'input-tokens');
    check(wholeWithin(details.nativeDimensions, 1, MAX_NATIVE_DIMENSIONS) && space.dimensions <= details.nativeDimensions, 'native-dimensions');
    check(details.matryoshka.length <= MAX_MATRYOSHKA_WIDTHS
      && new Set(details.matryoshka).size === details.matryoshka.length
      && details.matryoshka.every((width) => wholeWithin(width, 1, details.nativeDimensions)), 'widths');
    check(space.dimensions === details.nativeDimensions || details.matryoshka.includes(space.dimensions), 'dimensions-not-served');
  }
  check(Buffer.byteLength(manifestDocument(manifest), 'utf8') <= MAX_MANIFEST_BYTES, 'too-large');
}

function membersAre(value: JsonObject, required: readonly string[], optional: readonly string[]): boolean {
  return required.every((name) => value.members.has(name))
    && [...value.members.keys()].every((name) => required.includes(name) || optional.includes(name));
}

function textOf(value: JsonObject, name: string): string {
  const member = value.members.get(name);
  return typeof member === 'string' ? member : refuse('not-a-text');
}

/** A whole number of a document is written in digits only: `768.0` and `7.68e2` are not, so that every reader takes
 *  the same documents. */
function wholeNumber(value: JsonValue | undefined): number {
  if (!(value instanceof JsonNumber) || !DIGITS_ONLY.test(value.source)) return refuse('not-a-whole-number');
  const whole = Number(value.source);
  return whole <= MAX_WHOLE_NUMBER ? whole : refuse('not-a-whole-number');
}

function listOf(value: JsonValue | undefined): readonly JsonValue[] | null {
  return Array.isArray(value) ? value : null;
}

function manifestOfJson(document: JsonValue): EmbeddingManifest {
  if (!(document instanceof JsonObject)) return refuse('not-an-object');
  check(membersAre(document, IDENTITY_MEMBERS, [DETAILS_MEMBER]), 'members');
  check(textOf(document, 'format') === MANIFEST_FORMAT, 'another-format');
  const sendDimensions = document.members.get('sendDimensions');
  if (typeof sendDimensions !== 'boolean') return refuse('not-a-truth-value');
  const space: EmbeddingSpace = {
    model: textOf(document, 'model'),
    revision: textOf(document, 'revision'),
    dimensions: wholeNumber(document.members.get('dimensions')),
    sendDimensions,
    queryPrefix: textOf(document, 'queryPrefix'),
    documentPrefix: textOf(document, 'documentPrefix'),
    normalization: textOf(document, 'normalization'),
  };
  const stated = document.members.get(DETAILS_MEMBER);
  const manifest: EmbeddingManifest = { space, details: stated === undefined || stated === null ? null : detailsOfJson(stated) };
  validateManifest(manifest);
  return manifest;
}

function detailsOfJson(value: JsonValue): ManifestDetails {
  if (!(value instanceof JsonObject)) return refuse('details-not-an-object');
  check(membersAre(value, DETAIL_MEMBERS, []), 'members');
  const widths = listOf(value.members.get('matryoshka'));
  if (widths === null) return refuse('widths-not-a-list');
  return {
    name: textOf(value, 'name'),
    weights: textOf(value, 'weights'),
    runtime: textOf(value, 'runtime'),
    dtype: textOf(value, 'dtype'),
    pooling: textOf(value, 'pooling'),
    maxInputTokens: wholeNumber(value.members.get('maxInputTokens')),
    nativeDimensions: wholeNumber(value.members.get('nativeDimensions')),
    matryoshka: widths.map((width) => wholeNumber(width)),
  };
}

/** The valid manifest of a document's text of at most `MAX_MANIFEST_BYTES` bytes of UTF-8, else the `manifest`
 *  failure, which holds no text of the document. */
export function parseManifest(text: string): EmbeddingManifest {
  check(text.length <= MAX_MANIFEST_BYTES && Buffer.byteLength(text, 'utf8') <= MAX_MANIFEST_BYTES, 'too-large');
  const reading = readJson(text);
  return reading.kind === 'value' ? manifestOfJson(reading.value) : refuse('not-json');
}
