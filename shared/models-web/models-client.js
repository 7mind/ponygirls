// DOM-free part of the "Models" view: reads and checks the two answers of /api/models/v1, shapes them into plain
// descriptions, computes every chart's geometry, formats numbers and times (UTC) and schedules the refresh.
// No DOM, no storage, no clock and no timer but the injected ones, no network but the injected `fetch`.
// Design: docs/drafts/20261205-0030-embedding-models/v2-models-web-design.md; the answer: shared/model-http/README.md.

import { MAX_MODELS_BYTES, UEBA_MEDIA_TYPE, decodeModelsResponse } from './models-ueba.js';

export const MODELS_API_PATH = '/api/models/v1';
export const MODELS_VERSION = 1;
export const MODELS_REQUEST_TIMEOUT_MS = 15_000;
export const RANGES = Object.freeze(['1h', '24h', '7d', '30d']);
export const RANGE_LABELS = Object.freeze({ '1h': '1 h', '24h': '24 h', '7d': '7 d', '30d': '30 d' });
/**
 * What a history of each range is (shared/model-http/README.md, "The answer"): its step, its number of points, and the
 * unit in which its busiest minute is placed (the two long ranges are read from hours and know the hour that held it).
 */
export const RANGE_SHAPES = Object.freeze({
  '1h': Object.freeze({ stepSeconds: 60, points: 60, busiestSeconds: 60 }), '24h': Object.freeze({ stepSeconds: 300, points: 288, busiestSeconds: 60 }),
  '7d': Object.freeze({ stepSeconds: 3600, points: 168, busiestSeconds: 3600 }), '30d': Object.freeze({ stepSeconds: 14400, points: 180, busiestSeconds: 3600 })
});
export const DEFAULT_RANGE = '24h';
/** The range the rate of a model change is read from. */
export const RATE_RANGE = '1h';
// The identity is checked every 30 s and the index read every minute; a history gains a point at its step, and the
// two long ranges gain theirs when an hour is settled.
export const SUMMARY_REFRESH_MS = 30_000;
export const HISTORY_REFRESH_MS = Object.freeze({ '1h': 60_000, '24h': 300_000, '7d': 3_600_000, '30d': 3_600_000 });

export const ROLES = Object.freeze(['embedding', 'annotation']);
/** The choices of "Calls" for a role: the purpose of the answer's entry and the words of the control and of the tile. */
export const PURPOSES = Object.freeze({
  embedding: Object.freeze([
    Object.freeze({ purpose: 'all', label: 'All', note: 'documents and queries' }),
    Object.freeze({ purpose: 'documents', label: 'Documents', note: 'documents' }),
    Object.freeze({ purpose: 'queries', label: 'Queries', note: 'queries' })
  ]),
  annotation: Object.freeze([
    Object.freeze({ purpose: 'all', label: 'All', note: 'annotation and MCP test' }),
    Object.freeze({ purpose: 'annotation', label: 'Annotation', note: 'annotation' }),
    Object.freeze({ purpose: 'mcp-test', label: 'MCP test', note: 'MCP test' })
  ])
});

// The eleven names an answer counts failures under, in the six kinds the charts show. The first five are always in
// the legend, in this order from the base line upwards; "Other" only where it occurs in the range.
export const FAILURE_KINDS = Object.freeze([
  Object.freeze({ key: 'timeout', label: 'Timeout', names: Object.freeze(['model-timeout']), always: true }),
  Object.freeze({ key: 'transport', label: 'Transport', names: Object.freeze(['model-transport']), always: true }),
  Object.freeze({ key: 'http', label: 'HTTP error', names: Object.freeze(['model-http']), always: true }),
  Object.freeze({ key: 'invalid', label: 'Invalid output', names: Object.freeze(['model-json', 'model-response-bound', 'model-output']), always: true }),
  Object.freeze({ key: 'busy', label: 'Busy', names: Object.freeze(['model-busy']), always: true }),
  Object.freeze({ key: 'other', label: 'Other', names: Object.freeze(['model-identity', 'invalid', 'config', 'other']), always: false })
]);
const FAILURE_NAMES = FAILURE_KINDS.flatMap(kind => kind.names);

// What differs by dashboard (<html data-app>): the word for what the index counts, the sentence about whose figures
// these are (only where the confirmed mockups have one), what a model change means for search (only where known), and
// of the index's third figure, the one that the answer calls `failed`, its words (`apart`), its status above 0
// (`apartStatus`) and the line under the figures while it is above 0 (`apartHint`, which follows the figure's words set
// strong; only where the dashboard has one). The line names the model by the words that the first figure has for it,
// which `indexPart` chooses once for both: "this model", and during a hold, where the page names two models, "the
// model the index was built with". Chronicle's index counts the pieces of its published sessions, and the page's word
// for one is "piece", not the mockups' "passage", which is that dashboard's word for another thing.
// The third figure's status above 0 is what its dot is drawn with (models.js, STATUS_CLASS): `danger` is the red dot
// of the class `status-danger`, and Chronicle's `warn` is the amber dot of the class `status-warn`, as the owner
// confirmed that figure drawn (2026-12-09). The second figure above 0 has the status `neutral`, the plain class
// `status`, in every dashboard.
//
// Chronicle's words for the second and the third figure, its line and its sentence of a change say what its server
// does (chronicle/server, IndexProfiles: `archive` counts the classes, `Archive.index` gives them to the answer,
// `semantic` refuses). The index counts the sessions that are not purged, of an enabled owner whose indexing is on,
// and published under a registered profile. Of those that are published under another embedding space than the
// deployment's:
//  - "waiting" (the answer's `pending`) is the server's class pending, a session of which all of this holds: its
//    owner targets the deployment's profile; its head has a job under that profile, and that job is queued or running;
//    what is published is its head revision; and no retry took that job since a start or a rebuild last queued it. It
//    waits to be embedded again as it stands. A reader's search for a text by its meaning (the search in the Semantic
//    or the Hybrid mode; the archive search with a text operand in such a mode) is refused, with the change's
//    refusal, while a session that the reader may read is of this class. An archive search in such a mode without a
//    text operand asks for no meaning and is not refused.
//  - "found by words only" (the answer's `failed`; the owner's word of 2026-12-09) is every other one, the server's
//    class waiting: a session of which one of those conditions does not hold. The owner's target is asked first.
//    Under an owner who targets another profile, or none, a session is counted here whatever job its head has under
//    the deployment's profile: a job there that failed or completed at an earlier time says nothing of work now.
//    The deployment embeds no such session while its owner targets another profile: it runs the jobs of its own
//    profile, for the owners who target it. That ends, for example, with the owner's rebuild (ReindexCohort.apply),
//    or, where both profiles are of one embedding space, with a profile switch (OwnerProfileSwitch), after which a
//    new revision of the session is indexed under the new target.
//    The usual cases are of an owner who targets the deployment's profile: the head's job failed; or that job is
//    queued or running, and the head is ahead of what is published (the session got a newer revision) or a retry took
//    the job. The condition counts others too, these among them:
//     - a head that has no job under the deployment's profile. A start queues one only for a head that has a job
//       under its owner's earlier target (EmbeddingSpaceChange.heads; `rowHeads` leaves out a head whose job there is
//       Complete while the head is not published under the destination's annotation identity), and a profile switch
//       moves the target and writes no job. A rebuild, and a later revision of the session, give the head a job;
//     - a head whose job under the deployment's profile is Complete, while what is published is of another space.
//       That job completed with a publication under the deployment's profile (PostgresArchive.switch writes both in
//       one transaction), and the session was published under another space after it. The job is queued again by a
//       single retry of it, which takes a job in any state (Jobs.retry), and by a rebuild; a later revision of the
//       session has a job of its own. That job is no failed job, and Retry failed, which takes failed jobs alone
//       (RetryFailedJobs), does not queue it.
//    The line states what holds of every session of this class, and gives the usual cases as examples: it does not
//    define the class, and it lists no kinds as all of them. What is published of such a session is of another
//    embedding space, so no leg by meaning of a search holds it; and the change's refusal waits for none, since it is
//    of pending sessions alone, and `visible`, which counts them for a reader, states that class by the conditions of
//    `archive`. The line does not say that nobody is refused for them: a session whose owner's target is no
//    registered profile is counted here where it is published under another space, and the server refuses its
//    readers as it did before a change (`unavailable`). Its last sentence points to Activity, which shows a signed-in
//    user that user's own jobs. The figure's words hold of the search in its lexical mode and of the archive search
//    in its Lexical and its Hybrid mode: neither the line nor the sentence says that the search's hybrid mode finds
//    no such session, by its words either.
export const APP_TEXT = Object.freeze({
  chronicle: Object.freeze({ unit: 'pieces', one: 'piece', scope: 'The figures cover the whole service, not only your conversations.',
    change: 'A semantic or hybrid search for a text is refused while a session that you can read is waiting to be embedded again; word search is not affected. '
      + 'A piece counted as found by words only is not waited for: no search finds it by its meaning, and word search finds it, until it is embedded again.',
    apart: 'found by words only', apartStatus: 'warn',
    apartHint: model => `these conversations' published pieces are not embedded with ${model}, and the refusal after a model change does not wait for them, `
      + `for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with ${model}. For your own failed jobs, see Activity.` }),
  haystack: Object.freeze({ unit: 'records', one: 'record', scope: null, change: null, apart: 'failed', apartStatus: 'danger', apartHint: null }),
  manure: Object.freeze({ unit: 'artifacts', one: 'artifact', scope: null, change: null, apart: 'failed', apartStatus: 'danger', apartHint: null }),
  blabber: Object.freeze({ unit: 'messages', one: 'message', scope: null, change: null, apart: 'failed', apartStatus: 'danger', apartHint: null })
});

export const TEXT = Object.freeze({
  title: 'Models',
  sub: 'The models this service calls, what its index holds of the embedding model and how the calls went.',
  foot: 'Measured by this service at its own client: a time includes the network and the wait for a free slot.',
  holdTitle: 'The embedding service reports another model than this index was built with',
  holdPaused: 'Nothing is embedded, and semantic and hybrid search are paused, until the server is restarted. Word search continues.',
  holdUndo: 'If the change of the service was not intended, put the earlier model back: the index then continues as it is.',
  noCalls: 'No calls in this range.',
  noCompleted: 'No completed calls in this range.',
  noFailures: 'No failures in this range.',
  notRecorded: 'Nothing was recorded in this range.',
  indexNotRead: 'The index was not read in this range.',
  noUsage: 'No call reported its tokens in this range.',
  dataNote: 'The same figures are in the table Data below.'
});

// ---------------------------------------------------------------------------------------------
// Errors

/** The server answered with a status that is no answer of the resource. */
export class ModelsApiError extends Error {
  constructor(status) { super(`Models request failed with status ${status}`); this.status = status; }
}
/** The answer is not UEBA or not of the shape of its version. `reason` names the first failed check. */
export class ModelsResponseError extends Error {
  constructor(reason) { super(`Invalid models response: ${reason}`); this.reason = reason; }
}
/** The answer is of another version than this module reads. */
export class ModelsVersionError extends Error {
  constructor(version) { super(`Models response of version ${version}`); this.version = version; }
}

const HTTP_UNAUTHORIZED = 401, HTTP_FORBIDDEN = 403, HTTP_UNAVAILABLE = 503;
/**
 * What the view makes of a failed read: `unauthorized` (401, 403), `unavailable` (503: the store), `version`, or
 * `failed` (anything else: another status, no answer in time, no UEBA, another shape). An aborted read is none of them:
 * callers ask `isAbort` first.
 */
export function classifyFailure(cause) {
  if (cause instanceof ModelsVersionError) return 'version';
  if (cause instanceof ModelsApiError && (cause.status === HTTP_UNAUTHORIZED || cause.status === HTTP_FORBIDDEN)) return 'unauthorized';
  if (cause instanceof ModelsApiError && cause.status === HTTP_UNAVAILABLE) return 'unavailable';
  return 'failed';
}
/** Whether a read ended because its own signal was aborted (the view left or paused), not because it ran out of time. */
export const isAbort = (cause, signal) => signal.aborted && cause instanceof Error && cause.name === 'AbortError';

// ---------------------------------------------------------------------------------------------
// Shapes of version 1 (members the view does not read are not looked at)

const isObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const isText = value => typeof value === 'string';
const isNonEmptyText = value => typeof value === 'string' && value.length > 0;
// A count is a whole number of zero or more as a browser reads it. One beyond 2^53 - 1 (a sum of a long range, or a
// provider's faulty report) is the nearest number a browser holds: shown as that, not refused.
// The server's numbers are of 64 bits: nothing it counts is beyond 2^63, and two counts never add up beyond a number.
const MAX_COUNT = 2 ** 63;
const isCount = value => Number.isInteger(value) && value >= 0 && value <= MAX_COUNT;
const isCountOrNull = value => value === null || isCount(value);
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$/;
const isInstant = value => typeof value === 'string' && INSTANT.test(value) && !Number.isNaN(Date.parse(value));
const HISTOGRAMS = ['wait', 'request', 'total'], PERCENTILES = ['p50', 'p95', 'p99'];
function fail(reason) { throw new ModelsResponseError(reason); }
function need(condition, reason) { if (!condition) fail(reason); }
function checkManifest(manifest, where) {
  need(isObject(manifest), where);
  for (const member of ['id', 'model', 'revision', 'normalization']) need(isNonEmptyText(manifest[member]), `${where}.${member}`);
  for (const member of ['queryPrefix', 'documentPrefix']) need(isText(manifest[member]), `${where}.${member}`);
  need(isCount(manifest.dimensions) && manifest.dimensions > 0, `${where}.dimensions`);
  const details = manifest.details;
  if (details === null) return;
  need(isObject(details), `${where}.details`);
  for (const member of ['name', 'weights', 'runtime', 'dtype', 'pooling']) need(isNonEmptyText(details[member]), `${where}.details.${member}`);
  for (const member of ['maxInputTokens', 'nativeDimensions']) need(isCount(details[member]) && details[member] > 0, `${where}.details.${member}`);
}
const SOURCES = ['reported', 'declared'];
function checkIdentity(identity) {
  need(isObject(identity), 'embedding.identity');
  switch (identity.state) {
    case 'declared': return;
    case 'verified': need(isInstant(identity.at), 'embedding.identity.at'); return;
    case 'unverified': need(isInstant(identity.since), 'embedding.identity.since'); return;
    case 'changed': need(isInstant(identity.since), 'embedding.identity.since'); checkManifest(identity.reported, 'embedding.identity.reported'); return;
    default: fail('embedding.identity.state');
  }
}
function checkEmbedding(embedding) {
  need(isObject(embedding), 'embedding');
  checkManifest(embedding.manifest, 'embedding.manifest');
  need(SOURCES.includes(embedding.source), 'embedding.source');
  checkIdentity(embedding.identity);
  need((embedding.source === 'declared') === (embedding.identity.state === 'declared'), 'embedding.identity.state for this source');
  need(embedding.rebuilding === undefined || embedding.rebuilding === true, 'embedding.rebuilding');
  need(embedding.earlierTruncated === undefined || embedding.earlierTruncated === true, 'embedding.earlierTruncated');
  const adopted = embedding.adopted;
  need(adopted === null || (isObject(adopted) && isNonEmptyText(adopted.id) && SOURCES.includes(adopted.source) && isInstant(adopted.at)), 'embedding.adopted');
  need(Array.isArray(embedding.earlier), 'embedding.earlier');
  embedding.earlier.forEach((entry, index) => {
    const where = `embedding.earlier[${index}]`;
    need(isObject(entry) && SOURCES.includes(entry.source) && isInstant(entry.from) && isInstant(entry.until), where);
    checkManifest(entry.manifest, `${where}.manifest`);
    need(entry.embedded === undefined || isCount(entry.embedded), `${where}.embedded`);
  });
}
function checkVersion(value) {
  need(isObject(value), 'no object');
  need(Number.isSafeInteger(value.version), 'version');
  if (value.version !== MODELS_VERSION) throw new ModelsVersionError(value.version);
}
function checkSummary(value) {
  checkVersion(value);
  need(isInstant(value.at), 'at');
  if (value.embedding !== null) checkEmbedding(value.embedding);
  const annotation = value.annotation;
  need(annotation === undefined || (isObject(annotation) && isNonEmptyText(annotation.model) && isNonEmptyText(annotation.revision) && isNonEmptyText(annotation.policy) && (annotation.profileIdentity === undefined || isNonEmptyText(annotation.profileIdentity))), 'annotation');
  const index = value.index;
  need(index === null || (isObject(index) && isInstant(index.minute) && ['sources', 'embedded', 'pending', 'failed'].every(member => isCount(index[member]))), 'index');
  return value;
}
function checkEntry(entry, where, { points, busiestSeconds }, covered) {
  // A count of a point is what was recorded: a number where the point was recorded (0 where nothing was counted) and
  // null exactly in a gap. So nothing that shows a recorded point meets a null of a count. A percentile is another
  // matter: it is null without an observation, also in a recorded point.
  const series = (value, name) => need(Array.isArray(value) && value.length === points && value.every((item, index) => (covered[index] === 0 ? item === null : isCount(item))), `${where}.${name}`);
  const percentiles = (value, name) => need(Array.isArray(value) && value.length === points && value.every(isCountOrNull), `${where}.${name}`);
  need(isObject(entry) && ROLES.includes(entry.role), `${where}.role`);
  need(PURPOSES[entry.role].some(choice => choice.purpose === entry.purpose), `${where}.purpose`);
  const range = entry.range;
  need(isObject(range), `${where}.range`);
  for (const member of ['completed', 'cancelled']) { series(entry[member], member); need(isCount(range[member]), `${where}.range.${member}`); }
  need(isObject(entry.failed) && isObject(range.failed), `${where}.failed`);
  for (const [name, values] of Object.entries(entry.failed)) { need(FAILURE_NAMES.includes(name), `${where}.failed.${name}`); series(values, `failed.${name}`); }
  for (const [name, count] of Object.entries(range.failed)) need(FAILURE_NAMES.includes(name) && isCount(count), `${where}.range.failed.${name}`);
  // An embedding entry is read for its texts. An annotation entry is read for the tokens its completed calls reported
  // (input, output) and for how many of them reported (`usageCalls`).
  const sized = entry.role === 'embedding' ? ['texts'] : ['inputTokens', 'outputTokens', 'usageCalls'];
  for (const member of sized) { series(entry[member], member); need(isCount(range[member]), `${where}.range.${member}`); }
  need(range.inFlightMax === undefined || isCount(range.inFlightMax), `${where}.range.inFlightMax`);
  for (const histogram of HISTOGRAMS) {
    need(isObject(entry[histogram]) && isObject(range[histogram]), `${where}.${histogram}`);
    series(entry[histogram].count, `${histogram}.count`); need(isCount(range[histogram].count), `${where}.range.${histogram}.count`);
    for (const percentile of PERCENTILES) { percentiles(entry[histogram][percentile], `${histogram}.${percentile}`); need(isCountOrNull(range[histogram][percentile]), `${where}.range.${histogram}.${percentile}`); }
  }
  // Null where no call ended in the range; else the calls of one minute, at least one, placed in the range's unit.
  const busiest = range.busiest;
  need(busiest === null || (isObject(busiest) && isCount(busiest.calls) && busiest.calls > 0 && isInstant(busiest.from) && busiest.seconds === busiestSeconds), `${where}.range.busiest`);
}
// A history is of its range exactly: the range's step, its number of points, and the span the two make. What is shaped
// and drawn afterwards (the words of a step, the labels counted back from `until`) relies on it.
function checkHistory(value, asked) {
  checkVersion(value);
  need(value.range === asked, 'range');
  const shape = RANGE_SHAPES[asked], { stepSeconds, points } = shape;
  need(value.stepSeconds === stepSeconds, 'stepSeconds');
  need(Array.isArray(value.covered) && value.covered.length === points && value.covered.every(isCount), 'covered');
  need(isInstant(value.from) && isInstant(value.until) && Date.parse(value.until) - Date.parse(value.from) === points * stepSeconds * MS_PER_SECOND, 'from, until');
  need(Array.isArray(value.calls), 'calls');
  value.calls.forEach((entry, index) => checkEntry(entry, `calls[${index}]`, shape, value.covered));
  need(isObject(value.index), 'index');
  for (const member of ['sources', 'embedded', 'pending', 'pendingMax', 'failed']) need(Array.isArray(value.index[member]) && value.index[member].length === points && value.index[member].every(isCountOrNull), `index.${member}`);
  need(Array.isArray(value.marks) && value.marks.every(mark => isObject(mark) && isInstant(mark.at) && isNonEmptyText(mark.id)), 'marks');
  return value;
}

// ---------------------------------------------------------------------------------------------
// The two reads

// Bound the bytes actually delivered by the stream, even with no Content-Length or after content decoding.
async function frame({ headers, body }) {
  const reject = reason => {
    if (body !== null) void body.cancel().catch(() => {});
    fail(reason);
  };
  if (headers.get('Content-Type')?.toLowerCase() !== UEBA_MEDIA_TYPE || body === null) reject('no UEBA');
  if (Number(headers.get('Content-Length')) > MAX_MODELS_BYTES) reject('too large');
  const reader = body.getReader();
  const chunks = [];
  let length = 0;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > MAX_MODELS_BYTES) {
        void reader.cancel().catch(() => {});
        fail('too large');
      }
      chunks.push(value);
    }
  } finally { reader.releaseLock(); }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return bytes;
}

/**
 * `summary(signal)` and `history(range, signal)`: one GET each, as the dashboard's session, accepting only UEBA.
 * A read ends with the checked answer or throws ModelsApiError, ModelsResponseError,
 * ModelsVersionError, the fetch's own failure, or an abort of `signal` or of the read's time (`requestTimeoutMs`).
 */
export function createModelsClient({ fetch, requestTimeoutMs }) {
  async function get(path, signal, check) {
    const endpoint = MODELS_API_PATH + path;
    const response = await fetch(endpoint, { method: 'GET', credentials: 'same-origin', cache: 'no-store', redirect: 'error',
      signal: AbortSignal.any([AbortSignal.timeout(requestTimeoutMs), signal]), headers: { Accept: UEBA_MEDIA_TYPE } });
    let data;
    try { data = decodeModelsResponse(endpoint, response.status, await frame(response)); } catch (cause) {
      if (signal.aborted || cause instanceof ModelsResponseError) throw cause;
      throw new ModelsResponseError('no UEBA');
    }
    // Only the service's typed refusals may invalidate a session or change the store's status.
    if (!response.ok) throw new ModelsApiError(response.status);
    return check(data);
  }
  return {
    summary: signal => get('', signal, checkSummary),
    history(range, signal) {
      if (!RANGES.includes(range)) throw new Error(`No such range: ${range}`);
      return get(`/history/${range}`, signal, value => checkHistory(value, range));
    }
  };
}

// ---------------------------------------------------------------------------------------------
// Numbers and times. Every time of this view is UTC.

const MS_PER_SECOND = 1000, SECONDS_PER_MINUTE = 60, MINUTES_PER_HOUR = 60, HOURS_PER_DAY = 24;
const MS_PER_MINUTE = MS_PER_SECOND * SECONDS_PER_MINUTE, MS_PER_HOUR = MS_PER_MINUTE * MINUTES_PER_HOUR, MS_PER_DAY = MS_PER_HOUR * HOURS_PER_DAY;
const MICROS_PER_MILLI = 1000, MILLION = 1_000_000;
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const WHOLE = new Intl.NumberFormat('en-US', { maximumFractionDigits: 0 });
const ONE_DECIMAL = new Intl.NumberFormat('en-US', { minimumFractionDigits: 1, maximumFractionDigits: 1 });
// A sum of tokens as a tile shows it: whole below a million; from there in millions with one decimal ("136.1", "M"),
// since a number of nine digits does not fit a tile.
const tokenSum = count => (count < MILLION ? { value: formatCount(count), unit: null } : { value: ONE_DECIMAL.format(count / MILLION), unit: 'M' });
const DASH = '–';
const two = value => String(value).padStart(2, '0');

/** A whole number with a comma for thousands. */
export function formatCount(value) {
  if (!Number.isFinite(value)) throw new Error(`No count: ${value}`);
  return WHOLE.format(Math.round(value));
}
// A duration of whole microseconds, in milliseconds: whole from 10 ms on, one decimal below.
const WHOLE_MILLIS_FROM = 10;
export function formatMillis(micros) {
  const millis = micros / MICROS_PER_MILLI, tenth = Math.round(millis * 10) / 10;
  return tenth >= WHOLE_MILLIS_FROM ? formatCount(millis) : tenth.toFixed(1);
}
// A rate with three significant digits ("0.117", "8.31", "34.9"); whole from 100 on.
const WHOLE_RATE_FROM = 100, RATE_DIGITS = 3;
export function formatRate(value) {
  if (value === 0) return '0';
  return value >= WHOLE_RATE_FROM ? formatCount(value) : String(Number(value.toPrecision(RATE_DIGITS)));
}
/** A share of `part` in `whole` in per cent with two decimals; "0" for none. */
export function formatShare(part, whole) {
  if (whole <= 0 || part < 0 || part > whole) throw new Error(`No share: ${part} of ${whole}`);
  return part === 0 ? '0' : (part / whole * 100).toFixed(2);
}
const dateOf = ms => { const date = new Date(ms); if (Number.isNaN(date.getTime())) throw new Error(`No time: ${ms}`); return date; };
const day = date => `${date.getUTCFullYear()}-${two(date.getUTCMonth() + 1)}-${two(date.getUTCDate())}`;
const clock = date => `${two(date.getUTCHours())}:${two(date.getUTCMinutes())}`;
/** "2026-12-05 14:00" */
export const formatMinute = ms => { const date = dateOf(ms); return `${day(date)} ${clock(date)}`; };
/** "2026-12-05 14:00 UTC" */
export const formatUtc = ms => `${formatMinute(ms)} UTC`;
/** "Dec 5 13:00" */
export const formatDay = ms => { const date = dateOf(ms); return `${MONTHS[date.getUTCMonth()]} ${date.getUTCDate()} ${clock(date)}`; };
const formatClock = ms => clock(dateOf(ms));
const formatDate = ms => { const date = dateOf(ms); return `${MONTHS[date.getUTCMonth()]} ${date.getUTCDate()}`; };
/** An age: "12 s", "7 min", "16 h", "2 h 12 min", "17 d" (days to the nearest). A time ahead of the answer's is "0 s". */
export function formatAge(ms) {
  if (!Number.isFinite(ms)) throw new Error(`No age: ${ms}`);
  const span = Math.max(0, ms);
  if (span < MS_PER_MINUTE) return `${Math.floor(span / MS_PER_SECOND)} s`;
  if (span < MS_PER_HOUR) return `${Math.floor(span / MS_PER_MINUTE)} min`;
  if (span < MS_PER_DAY) { const hours = Math.floor(span / MS_PER_HOUR), minutes = Math.floor(span % MS_PER_HOUR / MS_PER_MINUTE); return minutes === 0 ? `${hours} h` : `${hours} h ${minutes} min`; }
  return `${Math.round(span / MS_PER_DAY)} d`;
}
// A time still to pass: "about 40 min", "about 36 h", "about 12 d".
const MINUTES_UP_TO = 90 * MS_PER_MINUTE, HOURS_UP_TO = 48 * MS_PER_HOUR;
function formatRemaining(ms) {
  if (ms < MINUTES_UP_TO) return `about ${Math.max(1, Math.round(ms / MS_PER_MINUTE))} min`;
  return ms < HOURS_UP_TO ? `about ${Math.round(ms / MS_PER_HOUR)} h` : `about ${Math.round(ms / MS_PER_DAY)} d`;
}
/** "From 2026-12-04 14:00 to 2026-12-05 14:00 UTC."; the day once where both ends are of one. */
export function formatSpan(from, until) {
  const start = dateOf(from), end = dateOf(until);
  return `From ${formatMinute(from)} to ${day(start) === day(end) ? clock(end) : formatMinute(until)} UTC.`;
}
// The words for a step: "minute", "5 minutes", "hour", "4 hours".
function stepWords(seconds) {
  const plural = (count, word) => (count === 1 ? word : `${count} ${word}s`);
  if (seconds % (SECONDS_PER_MINUTE * MINUTES_PER_HOUR) === 0) return plural(seconds / (SECONDS_PER_MINUTE * MINUTES_PER_HOUR), 'hour');
  if (seconds % SECONDS_PER_MINUTE === 0) return plural(seconds / SECONDS_PER_MINUTE, 'minute');
  throw new Error(`No step of whole minutes: ${seconds} s`);
}
const capitalized = text => text.charAt(0).toUpperCase() + text.slice(1);
const counted = words => (/^\d/.test(words) ? words : `1 ${words}`);

// ---------------------------------------------------------------------------------------------
// Scales and time labels

// A value scale has three intervals. The step is the smallest of these mantissas times a power of ten whose threefold
// reaches the largest value; a scale of counts has whole steps.
const SCALE_INTERVALS = 3;
const SCALE_MANTISSAS = [1, 1.2, 1.5, 2, 3, 4, 5, 7];
const SCALE_EXACT_DIGITS = 12;
const exact = value => Number(value.toPrecision(SCALE_EXACT_DIGITS));
function tickLabel(value, decimals) {
  if (value === 0) return '0';
  if (value >= MILLION) return `${String(exact(value / MILLION))} M`;
  return new Intl.NumberFormat('en-US', { minimumFractionDigits: decimals, maximumFractionDigits: decimals }).format(value);
}
/** The scale for values up to `max` (at least 0): `top`, and four ticks `{value, label}` from 0 to the top. */
export function niceScale(max, whole) {
  if (!Number.isFinite(max) || max < 0) throw new Error(`No largest value: ${max}`);
  const least = max / SCALE_INTERVALS;
  let step = null, decimals = 0;
  for (let exponent = whole || least === 0 ? 0 : Math.floor(Math.log10(least)) - 1; step === null; exponent++) {
    for (const mantissa of SCALE_MANTISSAS) {
      const candidate = exact(mantissa * 10 ** exponent);
      if (whole && !Number.isInteger(candidate)) continue;
      if (exact(candidate * SCALE_INTERVALS) >= max) { step = candidate; decimals = Math.max(0, (Number.isInteger(mantissa) ? 0 : 1) - exponent); break; }
    }
  }
  const ticks = Array.from({ length: SCALE_INTERVALS + 1 }, (_, index) => { const value = exact(step * index); return { value, label: tickLabel(value, decimals) }; });
  return { top: ticks[SCALE_INTERVALS].value, ticks };
}

// Time labels stand at round times of the UTC clock: for the two short ranges at the last full quarter (hour) at or
// before the end and every 15 minutes (4 hours) back from it; for the long ones at UTC midnights, every (fifth) one
// back from the last.
const LABEL_STEP_MS = Object.freeze({ '1h': 15 * MS_PER_MINUTE, '24h': 4 * MS_PER_HOUR, '7d': MS_PER_DAY, '30d': 5 * MS_PER_DAY });
const LABEL_ROUND_MS = Object.freeze({ '1h': 15 * MS_PER_MINUTE, '24h': MS_PER_HOUR, '7d': MS_PER_DAY, '30d': MS_PER_DAY });
const LABEL_TEXT = Object.freeze({ '1h': formatClock, '24h': formatClock, '7d': formatDate, '30d': formatDate });
/** The time labels of a range, the oldest first: `{fraction, text}`, `fraction` being the place between `from` and `until`. */
export function timeLabels(from, until, range) {
  if (!RANGES.includes(range)) throw new Error(`No such range: ${range}`);
  if (!(from < until)) throw new Error('A range ends after it starts');
  const labels = [];
  for (let at = Math.floor(until / LABEL_ROUND_MS[range]) * LABEL_ROUND_MS[range]; at >= from; at -= LABEL_STEP_MS[range]) labels.unshift({ fraction: (at - from) / (until - from), text: LABEL_TEXT[range](at) });
  return labels;
}

// ---------------------------------------------------------------------------------------------
// The summary's description

const nameOf = manifest => (manifest.details === null ? manifest.model.slice(manifest.model.lastIndexOf('/') + 1) : manifest.details.name);
const dimensionsOf = manifest => (manifest.details !== null && manifest.details.nativeDimensions !== manifest.dimensions
  ? `${formatCount(manifest.dimensions)} of ${formatCount(manifest.details.nativeDimensions)} dimensions` : `${formatCount(manifest.dimensions)} dimensions`);
// A revision that begins with a commit id is shown as its first eight characters, an ellipsis and what follows it.
const COMMIT = /^[0-9a-f]{40}/, SHORT_ID = 8, ID_TAIL = 4;
function revisionOf(revision) {
  return COMMIT.test(revision) ? { t: 'revision', strong: revision.slice(0, SHORT_ID), rest: `…${revision.slice(COMMIT.exec(revision)[0].length)}` } : { t: 'revision', strong: revision, rest: '' };
}
const shortId = id => (id.length > SHORT_ID + ID_TAIL ? `${id.slice(0, SHORT_ID)}…${id.slice(-ID_TAIL)}` : id);
const time = iso => ({ t: 'time', iso, text: formatUtc(Date.parse(iso)) });
const strong = text => ({ t: 'strong', text });
const code = text => ({ t: 'code', text });
const muted = (...pieces) => ({ t: 'muted', pieces });
const age = key => ({ t: 'age', key });
const chip = (text, variant, icon) => ({ t: 'chip', text, variant, icon });

function embeddingCard(embedding, ages, at) {
  const { manifest, identity } = embedding, details = manifest.details;
  const state = identity.state === 'changed' ? 'other' : identity.state === 'unverified' ? 'unreachable' : 'in-use';
  const stateChip = { 'in-use': chip('In use', 'ok', null), other: chip('Service reports another model', 'warn', 'alert'), unreachable: chip('Not reachable', 'warn', 'alert') }[state];
  let identityRow;
  if (embedding.source === 'declared') identityRow = [chip('Declared in configuration', 'outline', null)];
  else if (identity.state === 'verified') { ages.identity = formatAge(at - Date.parse(identity.at)); identityRow = [chip('Reported by the service', 'info', null), muted('checked ', age('identity'), ' ago')]; }
  else if (identity.state === 'unverified') { ages.identity = formatAge(at - Date.parse(identity.since)); identityRow = [chip('Reported by the service', 'info', null), muted('no answer since ', time(identity.since), ' (', age('identity'), ')')]; }
  else identityRow = [chip('Reported by the service', 'info', null), muted('another model since ', time(identity.since))];
  const second = [{ label: 'Identity', pieces: identityRow, copy: null }];
  // "In use since" is the adoption of the bound manifest; another process's adoption of another one is no such time.
  if (embedding.adopted !== null && embedding.adopted.id === manifest.id) {
    ages.since = formatAge(at - Date.parse(embedding.adopted.at));
    second.push({ label: 'In use since', pieces: [time(embedding.adopted.at), muted('· ', age('since'), ' ago')], copy: null });
  }
  second.push({ label: 'Manifest', pieces: [code(shortId(manifest.id))], copy: { what: 'manifest id', value: manifest.id } });
  return {
    role: 'embedding', heading: 'Embedding', state, chip: stateChip, title: nameOf(manifest), id: manifest.model, none: null,
    facts: [[
      { label: 'Checkpoint', pieces: [revisionOf(manifest.revision)], copy: { what: 'checkpoint', value: manifest.revision } },
      { label: 'Vector', pieces: [`${dimensionsOf(manifest)} · ${manifest.normalization}`], copy: null },
      { label: 'Prompts', pieces: [{ t: 'prompts', query: manifest.queryPrefix, document: manifest.documentPrefix }], copy: null },
      { label: 'Runtime', pieces: [details === null ? { t: 'absent', text: 'Not stated: a declared identity has no runtime details' }
        : `${details.runtime} · ${details.dtype} · ${details.pooling} pooling · up to ${formatCount(details.maxInputTokens)} tokens`], copy: null }
    ], second]
  };
}
function annotationCard(annotation) {
  const second = [{ label: 'Identity', pieces: [chip('Declared in configuration', 'outline', null)], copy: null }];
  if (annotation.profileIdentity !== undefined) second.push({ label: 'Index profile', pieces: [code(annotation.profileIdentity)], copy: null });
  return {
    role: 'annotation', heading: 'Annotation', state: 'in-use', chip: chip('In use', 'ok', null), title: annotation.model.slice(annotation.model.lastIndexOf('/') + 1), id: annotation.model, none: null,
    facts: [[
      { label: 'Revision', pieces: [revisionOf(annotation.revision)], copy: { what: 'revision', value: annotation.revision } },
      { label: 'Request policy', pieces: [code(annotation.policy)], copy: null }
    ], second]
  };
}
function unconfiguredCard(words) {
  return {
    role: 'embedding', heading: 'Embedding', state: 'not-configured', chip: chip('Not configured', 'neutral', null), title: 'Not configured: word search only', id: null,
    none: `This server has no embedding service in its configuration. Search finds ${words.unit} by their words; semantic and hybrid search are not offered. There is no index of vectors and nothing to measure.`,
    facts: []
  };
}
// The line of a manifest in the notice of the hold: name · checkpoint · dimensions.
const manifestLine = manifest => [`${nameOf(manifest)} · `, revisionOf(manifest.revision), ` · ${dimensionsOf(manifest)}`];
function holdNotice(embedding, index, words, ages, at) {
  const { manifest, identity } = embedding;
  ages.hold = formatAge(at - Date.parse(identity.since));
  const built = embedding.adopted !== null && embedding.adopted.id === manifest.id ? [...manifestLine(manifest), ' · in use since ', time(embedding.adopted.at)] : manifestLine(manifest);
  const again = index === null ? 'embeds everything again' : `embeds all ${formatCount(index.sources)} ${index.sources === 1 ? words.one : words.unit} again`;
  return {
    kind: 'hold', variant: 'warn', role: 'alert', icon: 'alert', title: TEXT.holdTitle, progress: null,
    rows: [
      { term: 'Reported now', pieces: [...manifestLine(identity.reported), ' · since ', time(identity.since), ' (', age('hold'), ' ago)'] },
      { term: 'Index built with', pieces: built }
    ],
    paragraphs: [[TEXT.holdPaused], [`A restart takes the reported model into use and ${again}. ${TEXT.holdUndo}`]]
  };
}
function elsewhereNotice(embedding) {
  const { adopted, manifest } = embedding;
  return {
    kind: 'elsewhere', variant: 'neutral', role: 'status', icon: 'info', title: 'Another process of this service took another model into use', progress: null, rows: [],
    paragraphs: [['Manifest ', code(shortId(adopted.id)), ' is in use since ', time(adopted.at), '; this process serves ', code(shortId(manifest.id)), ' until it is restarted.']]
  };
}

// The rate of a model change: the growth of `index.embedded` between the first and the last recorded point of the
// one-hour history. Null where fewer than two points have a reading or the count did not grow. A growth so small
// that its rate reads "0" is shown as none either (changeNotice): beside it a time left would be of centuries.
const FULL_HOUR_FROM_MINUTES = 58;
function changeRate(history) {
  const values = history.index.embedded;
  const first = values.findIndex(value => value !== null), last = values.findLastIndex(value => value !== null);
  if (first < 0 || last <= first || values[last] <= values[first]) return null;
  const minutes = (last - first) * history.stepSeconds / SECONDS_PER_MINUTE;
  return { perMinute: (values[last] - values[first]) / minutes, minutes };
}
function changeNotice(embedding, index, rateHistory, words, ages, at) {
  const { manifest } = embedding, previous = embedding.earlier.length > 0 ? embedding.earlier[0].manifest : null;
  const paragraphs = [];
  const now = [nameOf(manifest), ' at ', strong(dimensionsOf(manifest)), ...(manifest.details === null ? [] : [' on ', strong(manifest.details.runtime)]), '.'];
  const since = [];
  if (embedding.adopted !== null && embedding.adopted.id === manifest.id) { ages.change = formatAge(at - Date.parse(embedding.adopted.at)); since.push('Since ', time(embedding.adopted.at), ' (', age('change'), ' ago) the index is built with '); }
  else since.push('The index is built with ');
  const before = [];
  if (previous !== null) {
    before.push(` Before, it was ${previous.model === manifest.model ? '' : `${nameOf(previous)} at `}${dimensionsOf(previous)}${previous.details === null ? '' : ` on ${previous.details.runtime}`}`);
    if (previous.details !== null && manifest.details !== null) {
      if (previous.details.weights === manifest.details.weights) before.push('; the weights are the same (', code(manifest.details.weights.slice(0, SHORT_ID)), ')');
      else before.push('; the weights are others');
    }
    before.push('.');
  }
  paragraphs.push([...since, ...now, ...before]);
  let progress = null;
  if (index !== null && index.sources > 0) {
    const share = Math.min(1, index.embedded / index.sources), percent = Math.round(share * 100);
    const rate = rateHistory === null ? null : changeRate(rateHistory);
    const shown = rate === null ? '0' : formatCount(rate.perMinute);
    let pace = null;
    if (shown !== '0') {
      const over = rate.minutes >= FULL_HOUR_FROM_MINUTES ? 'over the last hour' : `over the last ${Math.round(rate.minutes)} minutes`;
      const left = index.sources > index.embedded ? ` · ${formatRemaining((index.sources - index.embedded) / rate.perMinute * MS_PER_MINUTE)} left at this rate` : '';
      pace = `${shown} ${shown === '1' ? words.one : words.unit} per minute ${over}${left}`;
    }
    progress = {
      line: [strong(formatCount(index.embedded)), ' of ', strong(formatCount(index.sources)), ` ${index.sources === 1 ? words.one : words.unit} embedded again · ${percent} %`], pace,
      bar: { label: `${formatCount(index.embedded)} of ${formatCount(index.sources)} ${index.sources === 1 ? words.one : words.unit} embedded again, ${percent} per cent`, share, done: 'bar-again' }
    };
  }
  const after = words.change === null ? [] : [[words.change]];
  return { kind: 'change', variant: 'info', role: 'status', icon: 'info', title: `The embedding model changed: every ${words.one} is being embedded again`, rows: [], paragraphs, progress, after };
}
function indexPart(embedding, index, rateHistory, words, ages, at) {
  const notice = embedding.rebuilding === true ? changeNotice(embedding, index, rateHistory, words, ages, at) : null;
  if (index === null) return { notice, missing: 'The index has not been read yet.', figures: null, hint: null, bar: null };
  // The model that the index counts by, in the page's words: during a hold the page names two models. The first
  // figure and the line under the figures take the same words.
  const model = embedding.identity.state === 'changed' ? 'the model the index was built with' : 'this model';
  const unitOf = count => (count === 1 ? words.one : words.unit);
  return {
    notice, missing: null,
    figures: [
      { status: 'ok', count: formatCount(index.embedded), text: ` ${unitOf(index.embedded)} embedded with ${model}` },
      { status: index.pending > 0 ? 'neutral' : 'idle', count: formatCount(index.pending), text: ' waiting' },
      { status: index.failed > 0 ? words.apartStatus : 'idle', count: formatCount(index.failed), text: ` ${words.apart}` },
      { status: 'total', count: null, text: `of ${formatCount(index.sources)} ${unitOf(index.sources)}` }
    ],
    hint: words.apartHint === null || index.failed === 0 ? null : [strong(`${capitalized(words.apart)}:`), ` ${words.apartHint(model)}`],
    bar: notice !== null ? null : {
      label: `${formatCount(index.embedded)} of ${formatCount(index.sources)} ${unitOf(index.sources)} embedded, ${formatCount(index.pending)} waiting, ${formatCount(index.failed)} ${words.apart}`,
      share: index.sources === 0 ? 0 : Math.min(1, index.embedded / index.sources), done: 'bar-done'
    }
  };
}
function earlierPart(embedding, words) {
  return {
    unit: capitalized(words.unit),
    none: embedding.earlier.length === 0 ? 'No earlier model: this index has been built with one model since the first was recorded.' : null,
    truncated: embedding.earlierTruncated === true ? `The ${formatCount(embedding.earlier.length)} most recent are shown; the index has had more.` : null,
    rows: embedding.earlier.map(entry => ({
      since: formatMinute(Date.parse(entry.from)), until: formatMinute(Date.parse(entry.until)), name: nameOf(entry.manifest), id: entry.manifest.model, revision: revisionOf(entry.manifest.revision),
      dimensions: formatCount(entry.manifest.dimensions), embedded: entry.embedded === undefined ? null : formatCount(entry.embedded)
    }))
  };
}

/** The words of a dashboard; an unknown one is a host's mistake. */
export function appText(app) {
  if (!Object.hasOwn(APP_TEXT, app)) throw new Error(`<html data-app> names no dashboard of the Models view: ${app}`);
  return APP_TEXT[app];
}

/**
 * What the parts "In use" and "Index" show for a summary: plain data, texts as they are shown. `rateHistory` is the
 * one-hour history while a model change is worked off and it has been read, else null. Ages are in `ages` by key and
 * referred to as `{t: 'age', key}`; `structure` is the description without them, so that a caller can tell an answer
 * that only aged from one that changed.
 */
export function describeSummary(summary, rateHistory, app) {
  const words = appText(app), at = Date.parse(summary.at), ages = {};
  const { embedding } = summary, annotation = summary.annotation === undefined ? null : summary.annotation;
  const cards = [embedding === null ? unconfiguredCard(words) : embeddingCard(embedding, ages, at)];
  if (annotation !== null) cards.push(annotationCard(annotation));
  const notices = [];
  if (embedding !== null && embedding.identity.state === 'changed') notices.push(holdNotice(embedding, summary.index, words, ages, at));
  if (embedding !== null && embedding.adopted !== null && embedding.adopted.id !== embedding.manifest.id) notices.push(elsewhereNotice(embedding));
  const description = {
    sub: words.scope === null ? [TEXT.sub] : [TEXT.sub, words.scope], notices, cards,
    index: embedding === null ? null : indexPart(embedding, summary.index, rateHistory, words, ages, at),
    earlier: embedding === null ? null : earlierPart(embedding, words),
    roles: [...(embedding === null ? [] : ['embedding']), ...(annotation === null ? [] : ['annotation'])],
    rebuilding: embedding !== null && embedding.rebuilding === true
  };
  return { ...description, ages, structure: JSON.stringify(description) };
}

// ---------------------------------------------------------------------------------------------
// The history's description

const sum = values => values.reduce((total, value) => total + (value === null ? 0 : value), 0);
const rangeFailed = range => Object.values(range.failed).reduce((total, value) => total + value, 0);
/** The entry of `calls` for a role and a choice of "Calls": `all`, or the role's only entry where the answer has no `all`. */
export function entryOf(history, role, purpose) {
  const entries = history.calls.filter(entry => entry.role === role);
  const found = entries.find(entry => entry.purpose === purpose);
  if (found !== undefined) return found;
  return purpose === 'all' && entries.length === 1 ? entries[0] : null;
}
function tile(label, value, unit, note) { return { label, value, unit, note }; }
const callWord = count => (count === 1 ? 'call' : 'calls');
function tilesOf(entry, role, purpose, history) {
  const choice = PURPOSES[role].find(item => item.purpose === purpose);
  // `busiest.calls` is the calls of one minute. A range read from hours knows only the hour that held that minute.
  const BUSIEST = 'Busiest minute';
  const busiestWhen = busiest => (busiest.seconds === SECONDS_PER_MINUTE ? `${formatDay(Date.parse(busiest.from))} UTC` : `in the ${stepWords(busiest.seconds)} from ${formatDay(Date.parse(busiest.from))} UTC`);
  const sizeLabel = role === 'embedding' ? 'Texts' : 'Tokens';
  const calls = entry === null ? 0 : entry.range.completed + entry.range.cancelled + rangeFailed(entry.range);
  const nothing = history.covered.every(minutes => minutes === 0);
  // What was sent, of completed calls: texts, or the tokens the provider reported. The figure is decided by what was
  // counted of it, never by the count of completed calls: a call that ends while the recorder is drained can have its
  // numbers in two minutes, so a range's edge can hold texts or tokens without the call. An average names what it
  // divides by: the completed calls, or, where not every completed call reported its tokens, the calls that did.
  function sizeTile() {
    const completed = entry === null ? 0 : entry.range.completed;
    const sent = entry === null ? 0 : role === 'embedding' ? entry.range.texts : entry.range.inputTokens + entry.range.outputTokens;
    const reporting = entry === null ? 0 : role === 'embedding' ? completed : entry.range.usageCalls;
    if (sent > 0 || reporting > 0) {
      if (role === 'embedding') return tile(sizeLabel, formatCount(sent), null, completed === 0 ? 'of calls completed before the range' : `${(sent / completed).toFixed(1)} per completed call on average`);
      const shown = tokenSum(sent);
      const average = reporting === 0 ? '' : ` · ${formatCount(sent / reporting)} per ${reporting === completed ? 'completed' : 'reporting'} call on average`;
      return tile(sizeLabel, shown.value, shown.unit, `input and output${average}`);
    }
    if (calls === 0) return tile(sizeLabel, nothing ? DASH : '0', null, nothing ? 'nothing recorded' : 'nothing was sent');
    return tile(sizeLabel, DASH, null, completed === 0 ? 'no completed calls' : 'no call reported its tokens');
  }
  if (calls === 0) {
    const none = nothing ? 'nothing recorded' : 'no calls';
    return [tile('Calls', nothing ? DASH : '0', null, choice.note), sizeTile(), tile('Median', DASH, null, none), tile('95th percentile', DASH, null, none), tile('Failed', DASH, null, none), tile(BUSIEST, DASH, null, none)];
  }
  const range = entry.range, failed = rangeFailed(range);
  const percentile = micros => (micros === null ? tile('', DASH, null, 'no completed calls') : tile('', formatMillis(micros), 'ms', 'per call, over the range'));
  const busiest = range.busiest;
  return [
    tile('Calls', formatCount(calls), null, choice.note),
    sizeTile(),
    { ...percentile(range.total.p50), label: 'Median' },
    { ...percentile(range.total.p95), label: '95th percentile' },
    tile('Failed', formatShare(failed, calls), '%', `${formatCount(failed)} of ${formatCount(calls)} ${callWord(calls)}`),
    busiest === null ? tile(BUSIEST, DASH, null, 'not known')
      : tile(BUSIEST, formatCount(busiest.calls), callWord(busiest.calls), `${busiestWhen(busiest)}${range.inFlightMax === undefined ? '' : ` · at most ${formatCount(range.inFlightMax)} in flight`}`)
  ];
}

/**
 * What the part "Performance" shows for a history and a selection `{role, purpose}`: the range's line, the six tiles,
 * the four charts (series in the units shown, legends, labels) and the words of a point. A chart's `empty` is the
 * sentence it shows in place of data, or null.
 */
export function describeHistory(history, selection, app) {
  const words = appText(app), { role, purpose } = selection;
  if (!ROLES.includes(role) || !PURPOSES[role].some(choice => choice.purpose === purpose)) throw new Error(`No such selection: ${role}, ${purpose}`);
  const from = Date.parse(history.from), until = Date.parse(history.until), points = history.covered.length, step = history.stepSeconds;
  const entry = entryOf(history, role, purpose);
  // Points after the last recorded one are not yet recorded; an unrecorded point before it is a gap.
  const lastRecorded = history.covered.findLastIndex(minutes => minutes > 0);
  const state = history.covered.map((minutes, index) => (minutes > 0 ? 'recorded' : index > lastRecorded ? 'ahead' : 'gap'));
  const nothing = lastRecorded < 0;
  const calls = entry === null ? 0 : entry.range.completed + entry.range.cancelled + rangeFailed(entry.range);
  const per = stepWords(step), column = `${capitalized(per)} from`;
  const labels = timeLabels(from, until, history.range);
  const marks = history.marks.map(mark => (Date.parse(mark.at) - from) / (until - from)).filter(fraction => fraction >= 0 && fraction <= 1);
  const gaps = [];
  state.forEach((value, index) => { if (value !== 'gap') return; const last = gaps.at(-1); if (last !== undefined && last.end === index) last.end = index + 1; else gaps.push({ start: index, end: index + 1 }); });
  const base = { labels, marks, gaps, points, gapNote: gaps.length > 0 };
  // The calls that ended in a recorded point: completed, cancelled and failed.
  const ended = index => (entry === null ? 0 : sum([entry.completed[index], entry.cancelled[index], ...Object.values(entry.failed).map(values => values[index])]));
  const times = Array.from({ length: points }, (_, index) => formatDay(from + index * step * MS_PER_SECOND));
  const cell = value => (value === null ? DASH : value);
  const table = (name, columns, row) => ({
    name: `${name}, the data of the chart`, columns: [column, ...columns], count: `${formatCount(points)} rows · newest first · times in UTC`,
    rows: () => Array.from({ length: points }, (_, back) => { const index = points - 1 - back; return state[index] === 'recorded' ? { time: times[index], cells: row(index).map(cell), note: null } : { time: times[index], cells: [], note: state[index] === 'gap' ? 'not recorded' : 'not yet recorded' }; })
  });
  const noCalls = nothing ? TEXT.notRecorded : calls === 0 ? TEXT.noCalls : null;
  const noCompleted = noCalls !== null ? noCalls : entry.range.completed === 0 ? TEXT.noCompleted : null;
  const lower = sentence => `${sentence.charAt(0).toLowerCase()}${sentence.slice(1, -1)}`;

  const milli = values => values.map((value, index) => (value === null || state[index] !== 'recorded' ? null : value / MICROS_PER_MILLI));
  const latencySeries = entry === null ? [] : [['p99', '99th percentile'], ['p95', '95th percentile'], ['p50', 'Median']].map(([key, label]) => ({ key, label, values: milli(entry.total[key]) }));
  const latency = {
    ...base, id: 'latency', title: 'Latency', unit: 'milliseconds per call', kind: 'lines', whole: false, empty: noCompleted,
    label: noCompleted === null ? `Latency in milliseconds: median, 95th and 99th percentile of each point. ${TEXT.dataNote}` : `Latency: ${lower(noCompleted)}`,
    series: latencySeries, legend: [['p50', 'Median'], ['p95', '95th percentile'], ['p99', '99th percentile']].map(([key, label]) => ({ sample: `line-${key}`, label })),
    table: table('Latency', ['Calls', 'Median, ms', '95th, ms', '99th, ms'], index => [formatCount(ended(index)), ...PERCENTILES.map(key => (entry === null || entry.total[key][index] === null ? null : formatMillis(entry.total[key][index])))])
  };
  // What a point sent: its texts, or the tokens its calls reported, wherever any were counted in it. A point in which
  // calls completed, none reported and no token is there has no number of tokens (not known is not zero); a point
  // without a completed call and without a token sent none.
  const tokensAt = index => {
    const input = entry.inputTokens[index], output = entry.outputTokens[index];
    if (input === null || output === null) return null;
    return input + output > 0 || entry.usageCalls[index] > 0 || entry.completed[index] === 0 ? input + output : null;
  };
  const sized = entry === null ? null : role === 'embedding' ? entry.texts : entry.inputTokens.map((_, index) => tokensAt(index));
  const anySent = entry !== null && (role === 'embedding' ? entry.range.texts > 0 : entry.range.inputTokens + entry.range.outputTokens > 0 || entry.range.usageCalls > 0);
  const noTokens = anySent ? null : noCompleted !== null ? noCompleted : role === 'annotation' ? TEXT.noUsage : null;
  // Where not every completed call reported its tokens the chart says whose its tokens are.
  const partly = role === 'annotation' && entry !== null && entry.range.usageCalls < entry.range.completed;
  const rate = index => (sized === null || state[index] !== 'recorded' || sized[index] === null ? null : sized[index] / (history.covered[index] * SECONDS_PER_MINUTE));
  const size = role === 'embedding' ? { many: 'texts', title: 'Texts', legend: 'Texts sent to the model', label: 'Throughput in texts per second.' }
    : { many: 'tokens', title: 'Tokens', legend: partly ? 'Input and output tokens of the calls that reported their tokens' : 'Input and output tokens', label: 'Throughput in tokens per second, input and output together.' };
  // An annotation row has the calls that reported their tokens beside the calls that ended: its tokens are theirs.
  // The annotation model's table has a column more than the embedding model's, in the same half of the page: its
  // headers are short, and the legend says whose tokens they are.
  const reportedColumn = role === 'annotation' ? ['Reported'] : [];
  const reportedCell = index => (role === 'annotation' ? [formatCount(entry === null ? 0 : entry.usageCalls[index])] : []);
  const throughput = {
    ...base, id: 'throughput', title: 'Throughput', unit: `${size.many} per second`, kind: 'area', whole: false, empty: noTokens,
    label: noTokens === null ? `${size.label} ${TEXT.dataNote}` : `Throughput: ${lower(noTokens)}`,
    series: [{ key: 'main', label: size.legend, values: Array.from({ length: points }, (_, index) => rate(index)) }], legend: [{ sample: 'area', label: size.legend }],
    table: table('Throughput', ['Calls', ...reportedColumn, size.title, role === 'annotation' ? 'Per second' : `${size.title} per second`], index => [formatCount(ended(index)), ...reportedCell(index), sized === null || sized[index] === null ? null : formatCount(sized[index]), rate(index) === null ? null : formatRate(rate(index))])
  };
  const kindValues = kind => Array.from({ length: points }, (_, index) => (entry === null || state[index] !== 'recorded' ? 0 : sum(kind.names.filter(name => Object.hasOwn(entry.failed, name)).map(name => entry.failed[name][index]))));
  const stacks = FAILURE_KINDS.map(kind => ({ key: kind.key, label: kind.label, always: kind.always, values: kindValues(kind) })).filter(stack => stack.always || sum(stack.values) > 0);
  const failedTotal = sum(stacks.flatMap(stack => stack.values));
  const noFailures = noCalls !== null ? noCalls : failedTotal === 0 ? TEXT.noFailures : null;
  const failures = {
    ...base, id: 'failures', title: 'Failures', unit: `failed calls per ${per}`, kind: 'bars', whole: true, empty: noFailures,
    label: noFailures === null ? `Failed calls of each point, stacked by kind. ${TEXT.dataNote}` : noFailures === TEXT.noFailures ? 'Failures: none in this range' : `Failures: ${lower(noFailures)}`,
    series: stacks, legend: stacks.map(stack => ({ sample: `kind-${stack.key}`, label: stack.label })),
    table: table('Failures', ['Calls', 'Failed', ...stacks.map(stack => stack.label)], index => [formatCount(ended(index)), formatCount(sum(stacks.map(stack => stack.values[index]))), ...stacks.map(stack => formatCount(stack.values[index]))])
  };
  const waiting = history.index.pendingMax, noIndex = nothing ? TEXT.notRecorded : waiting.every(value => value === null) ? TEXT.indexNotRead : null;
  const backlog = {
    ...base, id: 'backlog', title: 'Waiting to be embedded', unit: `${words.unit} · not narrowed by Calls`, kind: 'area', whole: true, empty: noIndex,
    label: noIndex === null ? `${capitalized(words.unit)} waiting to be embedded. ${TEXT.dataNote}` : `Waiting to be embedded: ${lower(noIndex)}`,
    series: [{ key: 'main', label: `${capitalized(words.unit)} waiting`, values: waiting }], legend: [{ sample: 'area', label: `${capitalized(words.unit)} waiting` }],
    table: table('Waiting to be embedded', ['Waiting'], index => [waiting[index] === null ? null : formatCount(waiting[index])])
  };
  return {
    range: history.range, span: formatSpan(from, until), tiles: tilesOf(entry, role, purpose, history), charts: [latency, throughput, failures, backlog],
    foot: `${TEXT.foot} One point is ${counted(per)}.`
  };
}

// ---------------------------------------------------------------------------------------------
// A chart's geometry. One unit is one CSS pixel: the width is the measured width of the chart's body.

export const CHART_HEIGHT = 200;
const PLOT_LEFT = 48, PLOT_RIGHT_INSET = 6, PLOT_TOP = 20, PLOT_BASE = 176;
const Y_LABEL_GAP = 6, X_TICK = 4, X_LABEL_DROP = 17, HALF_PIXEL = 0.5;
const MARK_TOP = 3, MARK_LABEL_Y = 13, MARK_LABEL_GAP = 5, MARK_LABEL_WIDTH = 92, MARK_LABEL_LEFT_FROM = 0.75, MARK_LABEL = 'model changed';
const MARKER_MIN_POINT_PX = 8, MARKER_RADIUS = 2.6, TRIANGLE_UP = 3.4, TRIANGLE_HALF = 3.2, TRIANGLE_DOWN = 2.4;
const BAR_GAP_FROM_PX = 4, BAR_GAP = 1;
const TIME_LABEL_MIN_PITCH = 64, TIME_LABEL_HALF_WIDTH = 20;
/** The least width a chart is drawn at: below it the plot has no room. */
export const CHART_MIN_WIDTH = PLOT_LEFT + PLOT_RIGHT_INSET + TIME_LABEL_MIN_PITCH;

/** A coordinate with one decimal, a whole number without it. */
export function coord(value) { const text = value.toFixed(1); return text.endsWith('.0') ? text.slice(0, -2) : text; }

function runs(values) {
  const found = [];
  values.forEach((value, index) => { if (value === null) return; const last = found.at(-1); if (last !== undefined && last.end === index) last.end = index + 1; else found.push({ start: index, end: index + 1 }); });
  return found;
}
/**
 * The geometry of a chart of `describeHistory` at `width`: the frame (grid lines with their values, time ticks and
 * labels), the gaps' bands, the marks, and the data as paths, markers and rectangles; coordinates are texts as they
 * are written into attributes. An empty chart has its frame and `empty`, the place of its sentence.
 */
export function layoutChart(chart, width) {
  if (!Number.isFinite(width) || width < CHART_MIN_WIDTH) throw new Error(`A chart needs at least ${CHART_MIN_WIDTH} px: ${width}`);
  const left = PLOT_LEFT, right = width - PLOT_RIGHT_INSET, span = right - left, points = chart.points;
  const xAt = fraction => left + fraction * span;
  const drawn = chart.empty === null;
  const values = drawn ? (chart.kind === 'bars' ? Array.from({ length: points }, (_, index) => chart.series.reduce((total, stack) => total + stack.values[index], 0)) : chart.series.flatMap(series => series.values.filter(value => value !== null))) : [];
  const scale = drawn ? niceScale(values.reduce((most, value) => Math.max(most, value), 0), chart.whole) : { top: SCALE_INTERVALS, ticks: Array.from({ length: SCALE_INTERVALS + 1 }, (_, index) => ({ value: index, label: index === 0 ? '0' : '' })) };
  const yAt = value => PLOT_BASE - value / scale.top * (PLOT_BASE - PLOT_TOP);
  const grid = scale.ticks.map(tick => { const y = Math.round(yAt(tick.value)) + HALF_PIXEL; return { base: tick.value === 0, d: `M${left} ${y}H${coord(right)}`, labelX: String(left - Y_LABEL_GAP), y: String(y), label: tick.label }; });
  // Time labels: where they stand closer than the least pitch, only every n-th is kept, counted from the newest.
  const pitch = chart.labels.length < 2 ? span : (chart.labels.at(-1).fraction - chart.labels.at(-2).fraction) * span;
  const stride = Math.max(1, Math.ceil(TIME_LABEL_MIN_PITCH / pitch));
  const ticks = chart.labels.filter((_, index) => (chart.labels.length - 1 - index) % stride === 0).map(label => {
    const x = Math.round(xAt(label.fraction)) + HALF_PIXEL;
    const anchor = label.fraction === 0 ? 'start' : xAt(label.fraction) + TIME_LABEL_HALF_WIDTH > width ? 'end' : 'middle';
    return { d: `M${x} ${PLOT_BASE}V${PLOT_BASE + X_TICK}`, x: coord(xAt(label.fraction)), y: String(PLOT_BASE + X_LABEL_DROP), anchor, text: label.text };
  });
  const gaps = chart.gaps.map(gap => ({ x: coord(xAt(gap.start / points)), y: String(PLOT_TOP), width: coord((gap.end - gap.start) / points * span), height: String(PLOT_BASE - PLOT_TOP) }));
  const frame = { width: coord(width), height: String(CHART_HEIGHT), viewBox: `0 0 ${coord(width)} ${CHART_HEIGHT}`, grid, ticks, gaps };
  // A legend's samples carry markers where a point is wide enough for one, also over an empty plot.
  const markers = chart.kind === 'lines' && span / points >= MARKER_MIN_POINT_PX;
  if (!drawn) return { ...frame, empty: { x: coord((left + right) / 2), y: coord((PLOT_TOP + PLOT_BASE) / 2), text: chart.empty }, marks: [], markers, lines: [], areas: [], bars: [] };

  let labelledUntil = -Infinity;
  const marks = chart.marks.map(fraction => {
    const x = Math.round(xAt(fraction)) + HALF_PIXEL, leftSide = fraction > MARK_LABEL_LEFT_FROM;
    const from = leftSide ? x - MARK_LABEL_GAP - MARK_LABEL_WIDTH : x + MARK_LABEL_GAP, labelled = from >= labelledUntil;
    if (labelled) labelledUntil = from + MARK_LABEL_WIDTH;
    return { d: `M${x} ${MARK_TOP}V${PLOT_BASE}`, label: labelled ? { x: String(leftSide ? x - MARK_LABEL_GAP : x + MARK_LABEL_GAP), y: String(MARK_LABEL_Y), end: leftSide, text: MARK_LABEL } : null };
  });
  const pointAt = (value, index) => [xAt((index + HALF_PIXEL) / points), yAt(value)];
  const lines = [], areas = [], bars = [];
  if (chart.kind === 'lines') {
    for (const series of chart.series) {
      const parts = [], shapes = [];
      for (const run of runs(series.values)) {
        for (let index = run.start; index < run.end; index++) { const [x, y] = pointAt(series.values[index], index); parts.push(`${index === run.start ? 'M' : 'L'}${coord(x)} ${coord(y)}`); if (markers || run.end - run.start === 1) shapes.push(markerShape(series.key, x, y)); }
      }
      lines.push({ key: series.key, d: parts.join(''), markers: shapes });
    }
  } else if (chart.kind === 'area') {
    for (const series of chart.series) {
      const fill = [], line = [], shapes = [];
      for (const run of runs(series.values)) {
        const dots = []; for (let index = run.start; index < run.end; index++) dots.push(pointAt(series.values[index], index));
        fill.push(`M${coord(dots[0][0])} ${PLOT_BASE}${dots.map(([x, y]) => `L${coord(x)} ${coord(y)}`).join('')}L${coord(dots.at(-1)[0])} ${PLOT_BASE}Z`);
        line.push(dots.map(([x, y], index) => `${index === 0 ? 'M' : 'L'}${coord(x)} ${coord(y)}`).join(''));
        // One point between two gaps has no width to fill and no neighbour to be joined with: it is drawn as a marker.
        if (dots.length === 1) shapes.push({ key: series.key, shape: 'circle', cx: coord(dots[0][0]), cy: coord(dots[0][1]), r: String(MARKER_RADIUS) });
      }
      areas.push({ key: series.key, area: fill.join(''), line: line.join(''), markers: shapes });
    }
  } else if (chart.kind === 'bars') {
    const step = span / points, spaced = step >= BAR_GAP_FROM_PX, barWidth = spaced ? step - BAR_GAP : step;
    for (let index = 0; index < points; index++) {
      let level = 0;
      for (const stack of chart.series) {
        const value = stack.values[index];
        if (value === 0) continue;
        const y0 = yAt(level), y1 = yAt(level + value);
        bars.push({ key: stack.key, x: coord(left + index * step + (spaced ? HALF_PIXEL : 0)), y: coord(y1), width: coord(barWidth), height: coord(y0 - y1) });
        level += value;
      }
    }
  } else throw new Error(`No such kind of chart: ${chart.kind}`);
  return { ...frame, empty: null, marks, markers, lines, areas, bars };
}
function markerShape(key, x, y) {
  if (key === 'p50') return { key, shape: 'circle', cx: coord(x), cy: coord(y), r: String(MARKER_RADIUS) };
  if (key === 'p95') return { key, shape: 'path', d: `M${coord(x)} ${coord(y - TRIANGLE_UP)}L${coord(x + TRIANGLE_HALF)} ${coord(y + TRIANGLE_DOWN)}H${coord(x - TRIANGLE_HALF)}Z` };
  if (key === 'p99') return { key, shape: 'rect', x: coord(x - MARKER_RADIUS), y: coord(y - MARKER_RADIUS), size: String(MARKER_RADIUS * 2) };
  throw new Error(`No marker for the series ${key}`);
}
/** The index's bar: the width of its filled part of 1000 units. */
export const BAR_UNITS = 1000;
export const barWidth = share => coord(Math.round(BAR_UNITS * share * 10) / 10);

// ---------------------------------------------------------------------------------------------
// The refresh of one resource

/**
 * Reads again and again while it runs, never two reads at a time: the next read is `intervalMs()` after the last one
 * settled, whatever it ended with. `read(signal)` resolves to true to go on and to false to end the refresh until
 * `restart()` (a session that is no longer authorized; an answer of another version); it must not reject: a
 * rejection is given to `fault` and ends the refresh too. `now()` is a clock in milliseconds that never runs back.
 * `ready()` says whether a read may be made now (the reader is on a visible page and has a box): it is asked each time
 * one is about to be made, and a read that may not is not made but looked at again an interval later.
 *
 *   start()    runs: reads at once when nothing was read yet or the last read is older than the interval, else when it is
 *   pause()    stops without forgetting when it last read; a read in flight is aborted and counts as not made
 *   restart()  reads at once, whatever ran before (a retry; another range): the refresh of a resource that ended
 *              after a refusal is the reader's to start again, and ends again when the read meets the same refusal
 */
export function createRefresher({ read, ready, intervalMs, now, setTimeout, clearTimeout, fault }) {
  let running = false, ended = false, settledAt = null, timer = null, flight = null;
  function arm(delay) { timer = setTimeout(() => { timer = null; go(); }, delay); }
  function go() {
    // Asked whenever a read is about to be made, whatever brought it: what would have paused the refresh may not have
    // run yet. A reader that is not ready is looked at again an interval later; the read stays as old as it was.
    if (!ready()) { arm(intervalMs()); return; }
    const controller = new AbortController(), mine = { controller };
    flight = mine;
    read(controller.signal).then(more => {
      if (flight !== mine) return;
      flight = null; settledAt = now();
      if (more !== true) { ended = true; return; }
      if (running) arm(intervalMs());
    }, cause => { if (flight === mine) { flight = null; ended = true; } fault(cause); });
  }
  function halt() { if (timer !== null) { clearTimeout(timer); timer = null; } if (flight !== null) { const { controller } = flight; flight = null; controller.abort(); } }
  return {
    start() {
      if (running) return;
      running = true;
      if (ended || flight !== null) return;
      const waited = settledAt === null ? Infinity : now() - settledAt, interval = intervalMs();
      if (waited >= interval) go(); else arm(interval - waited);
    },
    pause() { running = false; halt(); },
    restart() { halt(); ended = false; settledAt = null; if (running) go(); }
  };
}
