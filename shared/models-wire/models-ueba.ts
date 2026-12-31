// Local projections for the dashboard and its fixture servers. Only the generated DTOs cross the wire.
import { BaboonCodecContext, decodeUeba, encodeUeba } from './generated/typescript/BaboonSharedRuntime.js';
import { Summary } from './generated/typescript/ponygirls/models/api/Summary.js';
import { History } from './generated/typescript/ponygirls/models/api/History.js';
import { Failure } from './generated/typescript/ponygirls/models/api/Failure.js';

export { UEBA_MEDIA_TYPE } from './generated/typescript/BaboonSharedRuntime.js';
// The plane bounds readings and manifest texts at 2 MiB; leave room for the service's annotation settings too.
export const MAX_MODELS_BYTES = 4 * 1024 * 1024;
const root = '/api/models/v1';
const ctx = BaboonCodecContext.Compact;

function resource(path: string, status: number) {
  if (status === 200) {
    if (path === root) return 'summary';
    if (['1h', '24h', '7d', '30d'].some(range => path === `${root}/history/${range}`)) return 'history';
  } else if (Number.isInteger(status) && status >= 400 && status < 600 && path.startsWith('/api/models/')) {
    // Unknown paths under the plane are typed refusals too.
    return 'failure';
  }
  throw new Error('Invalid Models resource or status');
}

type Fields = Record<string, unknown>;
function fields(value: unknown): Fields {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) throw new Error('Invalid Models object');
  return value as Fields;
}
function records(value: unknown): Fields[] {
  if (!Array.isArray(value)) throw new Error('Invalid Models collection');
  return value.map(fields);
}
function present(value: Fields): Fields {
  return Object.fromEntries(Object.entries(value).filter(([, member]) => member !== null));
}

function summaryInput(value: Fields) {
  if (value.embedding === null) return value;
  const embedding = fields(value.embedding);
  const { state, ...payload } = fields(embedding.identity);
  if (typeof state !== 'string' || !['declared', 'verified', 'unverified', 'changed'].includes(state)) throw new Error('Invalid Models identity');
  const tag = state.charAt(0).toUpperCase() + state.slice(1);
  return { ...value, embedding: { ...embedding, identity: { [tag]: payload } } };
}
function historyInput(value: Fields) {
  return { ...value, calls: records(value.calls).map(({ wait, range, ...entry }) => {
    const totals = fields(range);
    return { ...entry, waitTime: wait, range: { ...totals, waitTime: totals.wait } };
  }) };
}
function failureInput(value: Fields) {
  if ('requestId' in value) {
    const { failure } = fields(fields(value.result).Error);
    return { Manure: { requestId: value.requestId, failure } };
  }
  if ('spans' in value) return { Haystack: value };
  if ('reason' in value) return { Blabber: value };
  return { Chronicle: value };
}

/** Encode fixture data in the plane's own shape. Supply bigint for exact counts above Number.MAX_SAFE_INTEGER. */
export function encodeModelsResponse(path: string, status: number, value: unknown): Uint8Array<ArrayBuffer> {
  const input = fields(value);
  switch (resource(path, status)) {
    case 'summary': return encodeUeba(Summary.binCodec(), Summary.jsonCodec().decode(ctx, summaryInput(input)));
    case 'history': return encodeUeba(History.binCodec(), History.jsonCodec().decode(ctx, historyInput(input)));
    case 'failure': return encodeUeba(Failure.binCodec(), Failure.jsonCodec().decode(ctx, failureInput(input)));
  }
}

// The generated JSON projection spells i64 as decimal text. Convert only known numeric fields to the browser's
// numbers, keeping null gaps distinct from recorded zeros and leaving even a purely numeric revision or id alone.
function counts(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(counts);
  if (value === null) return null;
  if (typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([key, member]) => [key, counts(member)]));
  return Number(value);
}
function summaryOutput(value: Fields) {
  const { embedding, annotation, index, ...summary } = value;
  let current = null;
  if (embedding !== null) {
    const { identity, earlier, adopted, ...model } = fields(embedding);
    const [tag, payload] = Object.entries(fields(identity))[0]!;
    current = { ...present(model), identity: { state: tag.toLowerCase(), ...fields(payload) }, adopted,
      earlier: records(earlier).map(({ embedded, ...entry }) => present({ ...entry, embedded: counts(embedded) })) };
  }
  let reading = null;
  if (index !== null) {
    const { minute, ...numbers } = fields(index);
    reading = { minute, ...fields(counts(numbers)) };
  }
  return { ...summary, embedding: current, ...(annotation === null ? {} : { annotation: present(fields(annotation)) }), index: reading };
}
function stats({ waitTime, ...counters }: Fields) {
  return fields(counts({ ...present(counters), wait: waitTime }));
}
function historyOutput(value: Fields) {
  return { ...value, index: counts(value.index), calls: records(value.calls).map(({ role, purpose, range, ...entry }) => {
    const { busiest, ...totals } = fields(range);
    return { role, purpose, ...stats(entry), range: { ...stats(totals),
      busiest: busiest === null ? null : { ...fields(busiest), calls: counts(fields(busiest).calls) } } };
  }) };
}
function failureOutput(value: Fields) {
  const [service, payload] = Object.entries(value)[0]!;
  if (service !== 'Manure') return fields(payload);
  const { requestId, failure } = fields(payload);
  return { requestId, result: { Error: { failure } } };
}

/** Decode one complete compact frame. The view checks the requested range, version and domain invariants. */
export function decodeModelsResponse(path: string, status: number, bytes: Uint8Array): Fields {
  if (!(bytes instanceof Uint8Array) || bytes.byteLength > MAX_MODELS_BYTES) throw new Error('Invalid Models frame');
  switch (resource(path, status)) {
    case 'summary': return summaryOutput(fields(Summary.jsonCodec().encode(ctx, decodeUeba(Summary.binCodec(), bytes))));
    case 'history': return historyOutput(fields(History.jsonCodec().encode(ctx, decodeUeba(History.binCodec(), bytes))));
    case 'failure': return failureOutput(fields(Failure.jsonCodec().encode(ctx, decodeUeba(Failure.binCodec(), bytes))));
  }
}
