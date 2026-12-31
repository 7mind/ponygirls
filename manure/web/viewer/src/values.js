/**
 * The values of an artifact over its content address: the GetValues and PutValues commands of
 * POST <artifact root>/__manure/current. No DOM here: a page's script and the viewer both build on this.
 *
 * A value is any JSON value. It travels and is stored as JSON text; `load` and `save` give and take values.
 */
import { BaboonCodecContext, UEBA_MEDIA_TYPE, encodeUeba, decodeUeba } from '../../dashboard/current/BaboonSharedRuntime.js';
import { ContentEnvelope, ContentCommand_GetValues, ContentCommand_PutValues, ServerEnvelope, Result_Error, ValueChange } from '../../dashboard/current/manure/api/index.js';
import { NIL_REQUEST_ID, errorCode, readUebaBody, requestId } from '../../dashboard/common.js';
const FETCH_DEADLINE_MS = 30000;
/** What an answer under the id of zeros can refuse with: made before the request was read, it says why the request
 * was not read, and nothing about the artifact. */
const UNREAD_REFUSALS = new Set(['bad-envelope', 'too-large', 'bad-host', 'tls-required', 'unavailable']);

/** A refusal by the server (`code` is its error code in lower case with hyphens: `not-editable`, `too-large`,
 * `quota-exceeded`, `rate-limited`, `password-required`, `grant-required`, `not-found`, …), or `unavailable` when no
 * answer of the service arrived. `status` is the HTTP status, 0 without an answer. */
export class ValuesError extends Error {
  constructor(code, status) {
    super(code);
    this.name = 'ValuesError';
    this.code = code;
    this.status = status;
  }
}

function isObject(value) { return value !== null && typeof value === 'object' && !Array.isArray(value); }

/** The JSON text of one value, as `JSON.stringify` writes it: a value it cannot write (undefined, a function, a
 * symbol, a BigInt, a cycle) is the caller's error; inside a value its rules hold (a number that is not finite is
 * null, as are undefined and functions in an array, which an object leaves out). */
export function valueText(key, value) {
  let text;
  try { text = JSON.stringify(value); }
  catch { throw new TypeError(`The value of ${JSON.stringify(key)} is not JSON.`); }
  if (text === undefined) throw new TypeError(`The value of ${JSON.stringify(key)} is not JSON.`);
  return text;
}

/** One edit as the command carries it: every own enumerable key of `values` is set, every key of `remove` removed. */
export function valueChange(values, remove) {
  if (!isObject(values)) throw new TypeError('Values must be an object of keys and JSON values.');
  if (!Array.isArray(remove) || remove.some(key => typeof key !== 'string')) throw new TypeError('remove must be an array of keys.');
  const set = Object.keys(values).map(key => ({ key, json: valueText(key, values[key]) }));
  if (set.length === 0 && remove.length === 0) throw new TypeError('Nothing to set or remove.');
  return { set, remove: [...remove] };
}

/** `{ editable, revision, updatedAt, values, json }` of a ValuesInfo result; anything else is not an answer of the
 * service. `values` are the values as `JSON.parse` gives them, `json` their texts as they are stored (a number of
 * more digits than a double holds is exact there only). A key becomes an own property whatever its name. */
export function valuesOf(result) {
  const info = isObject(result) && isObject(result.ValuesInfo) ? result.ValuesInfo.values : null;
  if (!isObject(info) || typeof info.editable !== 'boolean' || typeof info.revision !== 'string' || !/^(?:0|[1-9][0-9]*)$/.test(info.revision) ||
    !(info.updatedAt === null || typeof info.updatedAt === 'string') || !Array.isArray(info.entries)) throw new ValuesError('unavailable', 0);
  const pairs = info.entries.map(entry => {
    if (!isObject(entry) || typeof entry.key !== 'string' || typeof entry.json !== 'string') throw new ValuesError('unavailable', 0);
    try { return [entry.key, JSON.parse(entry.json)]; } catch { throw new ValuesError('unavailable', 0); }
  });
  return { editable: info.editable, revision: Number(info.revision), updatedAt: info.updatedAt, values: Object.fromEntries(pairs),
    json: Object.fromEntries(info.entries.map(entry => [entry.key, entry.json])) };
}

/**
 * The values of the artifact whose content command address is `endpoint` (`<artifact root>/__manure/current`).
 * `request(url, init)` performs one HTTP request (the browser's `fetch`); cookies of the content origin go along,
 * which is how an external or internal artifact knows its reader.
 */
export function valuesClient(endpoint, request) {
  async function command(body) {
    const id = requestId();
    // As the viewer's other requests: a controller and a timer, which every browser that runs the viewer has.
    const deadline = new AbortController();
    const timer = setTimeout(() => deadline.abort(), FETCH_DEADLINE_MS);
    let response, answer;
    try {
      response = await request(endpoint, {
        method: 'POST', credentials: 'same-origin', redirect: 'error', cache: 'no-store',
        headers: { 'Content-Type': UEBA_MEDIA_TYPE, Accept: UEBA_MEDIA_TYPE },
        body: encodeUeba(ContentEnvelope.binCodec(), new ContentEnvelope(id, ContentEnvelope.BaboonDomainVersion, body)),
        signal: deadline.signal,
      });
      answer = decodeUeba(ServerEnvelope.binCodec(), await readUebaBody(response));
    } catch { throw new ValuesError('unavailable', response ? response.status : 0); }
    finally { clearTimeout(timer); }
    // An answer is this request's by its id; a request refused before its envelope was read is answered under the
    // id of zeros.
    const own = answer.requestId === id;
    if (!own && answer.requestId !== NIL_REQUEST_ID) throw new ValuesError('unavailable', response.status);
    if (answer.result instanceof Result_Error) {
      const code = errorCode(answer.result.failure.code);
      throw new ValuesError(own || UNREAD_REFUSALS.has(code) ? code : 'unavailable', response.status);
    }
    if (!response.ok || !own) throw new ValuesError('unavailable', response.status);
    return valuesOf(ServerEnvelope.jsonCodec().encode(BaboonCodecContext.Default, answer).result);
  }
  return {
    /** The values as they are stored now. */
    async load() { return command(new ContentCommand_GetValues()); },
    /** One edit: `values` are set and `remove` are removed together; of two edits of a key the later holds.
     * Answers the values after it. Refused as a whole with a `ValuesError`; what is no edit is a `TypeError`. */
    async save(values = {}, { remove = [] } = {}) {
      const change = ValueChange.jsonCodec().decode(BaboonCodecContext.Default, valueChange(values, remove));
      return command(new ContentCommand_PutValues(change));
    },
  };
}
