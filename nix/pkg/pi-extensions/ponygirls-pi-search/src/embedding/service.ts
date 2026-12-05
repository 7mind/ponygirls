import { Buffer } from 'node:buffer';
import { checkedConfiguration, type EmbeddingConfiguration, type EmbeddingTransport } from './configuration.ts';
import type { EmbeddingDependencies } from './dependencies.ts';
import { EmbeddingError, type OutputFault } from './errors.ts';
import { exchanged, refuseCancelled, utf8Text } from './exchange.ts';
import { JsonNumber, parseKeepingNumbersOf, wholeValue } from './json.ts';
import { manifestId, manifestSnapshot, MAX_MANIFEST_BYTES, parseManifest, validateManifest, type EmbeddingManifest } from './manifest.ts';

export interface EmbeddingService {
  /** What the service serves, asked now (reported), or what the configuration declares (no request is made). */
  current(signal: AbortSignal): Promise<EmbeddingManifest>;
  /** A client bound to one manifest: it puts that manifest's prefixes before the texts, expects its dimensions,
   *  and, where the service reports its identity, refuses an answer that was not produced under it. It is bound to
   *  the manifest as it is at this call: a later change of the object it was given changes nothing. Throws the
   *  `manifest` failure for a manifest outside its bounds, and for one that is not the declared one. */
  bound(manifest: EmbeddingManifest): BoundEmbedder;
}

export interface BoundEmbedder {
  readonly manifest: EmbeddingManifest;
  /** One vector for each text, in the order of the texts: all of them, or a failure. */
  documents(texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]>;
  /** The vectors of the first of the texts, in their order: as many as one request holds, and at least one. It
   *  makes exactly one request, whatever the bounds of the configuration are; `documents` makes as many as the
   *  texts need. Every text is checked first, as `documents` checks it. */
  documentsInOneRequest(texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]>;
  query(text: string, signal: AbortSignal): Promise<Float32Array>;
}

/** The deadline of one request for the manifest: the reference's production value. */
export const MANIFEST_DEADLINE_MS = 10_000;

const ENCODING_FORMAT = 'float';
const INDEX_MEMBER = 'index';
const INPUT_SEPARATOR = ',';

/** The texts of one request, each as the JSON string of the text with its prefix, and where the first of them is
 *  among the texts of the call. */
interface Batch {
  readonly first: number;
  readonly inputs: readonly string[];
}

function utf8Bytes(text: string): number {
  return Buffer.byteLength(text, 'utf8');
}

class HttpBoundEmbedder implements BoundEmbedder {
  // The one snapshot of the bound manifest: what is shown as `manifest`, and what every request's prefix, expected
  // dimensions and stamp are taken from. It is private and has no setter, so nothing outside can put another in.
  readonly #manifest: EmbeddingManifest;
  readonly #stamped: boolean;
  private readonly transport: EmbeddingTransport;
  private readonly dependencies: EmbeddingDependencies;

  /** `manifest` is a snapshot that nothing can change; `stamped`: whether an answer must carry its id as its stamp. */
  constructor(manifest: EmbeddingManifest, transport: EmbeddingTransport, dependencies: EmbeddingDependencies, stamped: boolean) {
    this.#manifest = manifest;
    this.#stamped = stamped;
    this.transport = transport;
    this.dependencies = dependencies;
  }

  get manifest(): EmbeddingManifest {
    return this.#manifest;
  }

  // The request's body is `{"model":…,"input":[…],"encoding_format":"float"}`, with `"dimensions"` last where the
  // manifest says that they are sent. It is put together from its parts so that its size is known for every batch
  // before a batch is made.
  private get payloadHead(): string {
    return `{"model":${JSON.stringify(this.#manifest.space.model)},"input":[`;
  }

  private get payloadTail(): string {
    const { dimensions, sendDimensions } = this.#manifest.space;
    return `],"encoding_format":${JSON.stringify(ENCODING_FORMAT)}${sendDimensions ? `,"dimensions":${dimensions}` : ''}}`;
  }

  async documents(texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]> {
    refuseCancelled(signal);
    const batches = this.batches(texts, this.#manifest.space.documentPrefix);
    const vectors: Float32Array[] = [];
    for (const batch of batches) vectors.push(...await this.embedded(batch, signal));
    return vectors;
  }

  async documentsInOneRequest(texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]> {
    refuseCancelled(signal);
    const [first] = this.batches(texts, this.#manifest.space.documentPrefix);
    if (first === undefined) throw new Error('texts were made no request');
    return this.embedded(first, signal);
  }

  async query(text: string, signal: AbortSignal): Promise<Float32Array> {
    refuseCancelled(signal);
    const batches = this.batches([text], this.#manifest.space.queryPrefix);
    const [batch] = batches;
    if (batch === undefined || batches.length !== 1) throw new Error('one text was not made one request');
    const [vector] = await this.embedded(batch, signal);
    if (vector === undefined) throw new Error('an accepted answer to one text holds no vector');
    return vector;
  }

  /** The requests of a call: each takes the texts that follow, in their order, for as long as it stays within the
   *  bound of a batch and of a request. Throws the `input` failure, before anything is sent, for no text and for a
   *  text that no request can hold. */
  private batches(texts: readonly string[], prefix: string): Batch[] {
    const { maxBatch, maxInputBytes, maxRequestBytes } = this.transport;
    if (texts.length === 0) throw new EmbeddingError({ kind: 'input', fault: 'no-text', index: null });
    const frameBytes = utf8Bytes(this.payloadHead) + utf8Bytes(this.payloadTail);
    const separatorBytes = utf8Bytes(INPUT_SEPARATOR);
    const batches: Batch[] = [];
    let first = 0;
    let inputs: string[] = [];
    let bytes = frameBytes;
    texts.forEach((text, index) => {
      const input = prefix + text;
      if (!input.isWellFormed()) throw new EmbeddingError({ kind: 'input', fault: 'not-encodable', index });
      if (utf8Bytes(input) > maxInputBytes) throw new EmbeddingError({ kind: 'input', fault: 'input-bound', index });
      const encoded = JSON.stringify(input);
      const encodedBytes = utf8Bytes(encoded);
      if (frameBytes + encodedBytes > maxRequestBytes) throw new EmbeddingError({ kind: 'input', fault: 'request-bound', index });
      if (inputs.length === maxBatch || (inputs.length > 0 && bytes + separatorBytes + encodedBytes > maxRequestBytes)) {
        batches.push({ first, inputs });
        first = index;
        inputs = [];
        bytes = frameBytes;
      }
      bytes += (inputs.length > 0 ? separatorBytes : 0) + encodedBytes;
      inputs.push(encoded);
    });
    batches.push({ first, inputs });
    return batches;
  }

  private async embedded(batch: Batch, signal: AbortSignal): Promise<Float32Array[]> {
    const { operationUrl, credentialFile, deadlineMs, maxResponseBytes } = this.transport;
    const payload = `${this.payloadHead}${batch.inputs.join(INPUT_SEPARATOR)}${this.payloadTail}`;
    const stamp = this.#stamped ? manifestId(this.#manifest) : null;
    const body = await exchanged(this.dependencies, { url: operationUrl, credentialFile, payload, deadlineMs, maxBytes: maxResponseBytes, stamp }, signal);
    return vectorsOf(body, batch.inputs.length, this.#manifest.space.dimensions);
  }
}

function refuseOutput(fault: OutputFault): never {
  throw new EmbeddingError({ kind: 'output', fault });
}

/** A member of a JSON object that `JSON.parse` made; undefined for a value that is no object or has no such member. */
function member(value: unknown, name: string): unknown {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return undefined;
  return Object.hasOwn(value, name) ? (value as Readonly<Record<string, unknown>>)[name] : undefined;
}

/** A vector of an answer as 4-byte floats. Refused: another length than the manifest's dimensions, a member that is
 *  no number, a number that is not finite as it is or as a 4-byte float, and a vector that is zero in every place as
 *  4-byte floats. A vector is not normalised and its norm is not examined: the reference does neither. */
function vectorOf(embedding: unknown, dimensions: number): Float32Array {
  if (!Array.isArray(embedding) || embedding.length !== dimensions) return refuseOutput('vector');
  const vector = new Float32Array(dimensions);
  let zero = true;
  embedding.forEach((value: unknown, place) => {
    if (typeof value !== 'number' || !Number.isFinite(value) || !Number.isFinite(Math.fround(value))) return refuseOutput('vector');
    vector[place] = value;
    if (Math.fround(value) !== 0) zero = false;
  });
  return zero ? refuseOutput('vector') : vector;
}

/** The vectors of an answer's body in the order of the request's texts: `count` entries in `data`, each with its
 *  `index` and its `embedding`, the indices being 0 to `count`-1 in any order. An index is a whole number as it is
 *  written: `1e-400` is none, though a 64-bit float takes it for 0. */
function vectorsOf(body: Uint8Array, count: number, dimensions: number): Float32Array[] {
  const text = utf8Text(body);
  if (text === null) throw new EmbeddingError({ kind: 'not-json' });
  let answer: unknown;
  try {
    answer = parseKeepingNumbersOf(text, INDEX_MEMBER);
  } catch (error) {
    if (error instanceof SyntaxError || error instanceof RangeError) throw new EmbeddingError({ kind: 'not-json' });
    throw error;
  }
  const data = member(answer, 'data');
  if (!Array.isArray(data)) return refuseOutput('data');
  if (data.length !== count) return refuseOutput('count');
  const vectors = new Array<Float32Array | undefined>(count).fill(undefined);
  data.forEach((entry: unknown) => {
    const written = member(entry, INDEX_MEMBER);
    const index = written instanceof JsonNumber ? wholeValue(written) : null;
    if (index === null) return refuseOutput('index');
    const vector = vectorOf(member(entry, 'embedding'), dimensions);
    if (index < 0 || index >= count || vectors[index] !== undefined) return refuseOutput('indices');
    vectors[index] = vector;
  });
  return vectors.map((vector) => vector ?? refuseOutput('indices'));
}

/** The manifest of the body of an answer to the question for it: a valid one with details. */
function reportedManifestOf(body: Uint8Array): EmbeddingManifest {
  const text = utf8Text(body);
  if (text === null) throw new EmbeddingError({ kind: 'manifest', fault: 'not-json' });
  const manifest = parseManifest(text);
  if (manifest.details === null) throw new EmbeddingError({ kind: 'manifest', fault: 'no-details' });
  return manifest;
}

class ReportedService implements EmbeddingService {
  private readonly transport: EmbeddingTransport;
  private readonly manifestUrl: string;
  private readonly dependencies: EmbeddingDependencies;

  constructor(transport: EmbeddingTransport, manifestUrl: string, dependencies: EmbeddingDependencies) {
    this.transport = transport;
    this.manifestUrl = manifestUrl;
    this.dependencies = dependencies;
  }

  async current(signal: AbortSignal): Promise<EmbeddingManifest> {
    return reportedManifestOf(await exchanged(this.dependencies, {
      url: this.manifestUrl, credentialFile: this.transport.credentialFile, payload: null,
      deadlineMs: MANIFEST_DEADLINE_MS, maxBytes: MAX_MANIFEST_BYTES, stamp: null,
    }, signal));
  }

  bound(manifest: EmbeddingManifest): BoundEmbedder {
    const snapshot = manifestSnapshot(manifest);
    validateManifest(snapshot);
    return new HttpBoundEmbedder(snapshot, this.transport, this.dependencies, true);
  }
}

class DeclaredService implements EmbeddingService {
  private readonly transport: EmbeddingTransport;
  private readonly declared: EmbeddingManifest;
  private readonly dependencies: EmbeddingDependencies;

  constructor(transport: EmbeddingTransport, declared: EmbeddingManifest, dependencies: EmbeddingDependencies) {
    this.transport = transport;
    // A snapshot: the manifest that `current` gives to callers is the declared identity itself, and nothing can
    // change it.
    this.declared = manifestSnapshot(declared);
    this.dependencies = dependencies;
  }

  async current(signal: AbortSignal): Promise<EmbeddingManifest> {
    refuseCancelled(signal);
    return this.declared;
  }

  bound(manifest: EmbeddingManifest): BoundEmbedder {
    const snapshot = manifestSnapshot(manifest);
    validateManifest(snapshot);
    if (manifestId(snapshot) !== manifestId(this.declared)) throw new EmbeddingError({ kind: 'manifest', fault: 'not-the-declared' });
    // Nothing reports a declared identity, so no answer is checked for a stamp.
    return new HttpBoundEmbedder(snapshot, this.transport, this.dependencies, false);
  }
}

/** The embedding service of a configuration. Throws the `configuration` failure for a configuration that is invalid
 *  or states its identity in both ways or in neither, and the `manifest` failure for a declared space outside a
 *  manifest's bounds. Nothing is asked and nothing is read here. */
export function embeddingService(configuration: EmbeddingConfiguration, dependencies: EmbeddingDependencies): EmbeddingService {
  const { transport, identity } = checkedConfiguration(configuration);
  switch (identity.kind) {
    case 'reported': return new ReportedService(transport, identity.manifestUrl, dependencies);
    case 'declared': return new DeclaredService(transport, identity.manifest, dependencies);
  }
}
