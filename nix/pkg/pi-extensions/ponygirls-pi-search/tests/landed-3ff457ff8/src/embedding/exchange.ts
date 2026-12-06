import { readCredential } from './credential.ts';
import type { EmbeddingDependencies } from './dependencies.ts';
import { EmbeddingError } from './errors.ts';

/** The header of an embedding answer that names the id of the manifest its vectors were made under. */
export const SPACE_HEADER = 'X-Embedding-Space';

// The white space around a header's value on the wire is no part of the value; not every transport takes it off.
const AROUND_A_HEADER_VALUE = /^[\t ]+|[\t ]+$/g;

/** The statuses whose body a POST decodes are the reference's: every one below 400. */
const POST_ANSWERED_BELOW = 400;
/** Only a status of 200 to 299 is an answer to a GET. */
const GET_ANSWERED_FROM = 200;
const GET_ANSWERED_BELOW = 300;

export interface Exchange {
  readonly url: string;
  readonly credentialFile: string;
  /** The body of a POST; null for a GET. */
  readonly payload: string | null;
  readonly deadlineMs: number;
  readonly maxBytes: number;
  /** The id the answer's stamp must be; null where no stamp is checked. */
  readonly stamp: string | null;
}

/** Throws the `cancelled` failure for a signal that is aborted already. */
export function refuseCancelled(signal: AbortSignal): void {
  if (signal.aborted) throw new EmbeddingError({ kind: 'cancelled' });
}

/** Runs `work` until it ends, the deadline passes or the caller cancels, whichever is first. The signal given to
 *  `work` is aborted when the run ends, so that nothing of an abandoned request stays open. */
async function withinDeadline<T>(dependencies: EmbeddingDependencies, deadlineMs: number, signal: AbortSignal, work: (signal: AbortSignal) => Promise<T>): Promise<T> {
  refuseCancelled(signal);
  const request = new AbortController();
  let cancelTimer = (): void => undefined;
  let onAbort = (): void => undefined;
  const ended = new Promise<never>((_resolve, reject) => {
    cancelTimer = dependencies.timer.schedule(deadlineMs, () => reject(new EmbeddingError({ kind: 'deadline', deadlineMs })));
    onAbort = () => reject(new EmbeddingError({ kind: 'cancelled' }));
    signal.addEventListener('abort', onAbort);
  });
  try {
    return await Promise.race([work(request.signal), ended]);
  } finally {
    cancelTimer();
    signal.removeEventListener('abort', onAbort);
    request.abort();
  }
}

/** What a transport, an answer's headers or an answer's body threw may hold the request, whatever its class, so
 *  nothing of it is passed on: the failure is a new one. */
async function transported<T>(work: () => Promise<T>): Promise<T> {
  try {
    return await work();
  } catch {
    throw new EmbeddingError({ kind: 'transport' });
  }
}

/** Begins the cleanup of a body that is read no further. Nothing waits for it, and nothing it does is an outcome:
 *  the exchange is aborted when it ends, which is what closes the body. */
function abandoned(chunks: AsyncIterator<Uint8Array>): void {
  if (chunks.return === undefined) return;
  try {
    void Promise.resolve(chunks.return()).catch(() => undefined);
  } catch {
    // A cleanup that throws at once is as one that fails later.
  }
}

/** The bytes of a body of at most `maxBytes`; null for a longer one, of which nothing is read after the chunk that
 *  crosses the bound. */
async function bodyWithin(body: AsyncIterable<Uint8Array> | null, maxBytes: number): Promise<Uint8Array | null> {
  if (body === null) return new Uint8Array(0);
  const chunks = body[Symbol.asyncIterator]();
  const kept: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const next = await chunks.next();
    if (next.done === true) break;
    length += next.value.byteLength;
    if (length > maxBytes) {
      abandoned(chunks);
      return null;
    }
    kept.push(next.value);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of kept) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

/** The checks of an answer in their order: the status; the stamp, where one is required; then the body. Nothing of
 *  an answer is touched before the checks before it have passed. */
async function answered(dependencies: EmbeddingDependencies, exchange: Exchange, signal: AbortSignal): Promise<Uint8Array> {
  const credential = await readCredential(dependencies, exchange.credentialFile);
  // The exchange may have ended while the credential was read (its deadline, or its caller): nothing is sent then.
  if (signal.aborted) throw new EmbeddingError({ kind: 'cancelled' });
  const headers: (readonly [string, string])[] = [];
  if (exchange.payload !== null) headers.push(['Content-Type', 'application/json']);
  if (credential.length > 0) headers.push(['Authorization', `Bearer ${credential}`]);
  const answer = await transported(() => dependencies.fetch(exchange.url, { method: exchange.payload === null ? 'GET' : 'POST', headers, body: exchange.payload, signal, redirect: 'manual' }));
  const status = await transported(async () => answer.status);
  const isAnswer = exchange.payload === null ? status >= GET_ANSWERED_FROM && status < GET_ANSWERED_BELOW : status < POST_ANSWERED_BELOW;
  if (!isAnswer) throw new EmbeddingError({ kind: 'status', status });
  if (exchange.stamp !== null) {
    const stamp = await transported(async () => answer.headers.get(SPACE_HEADER));
    if (stamp === null) throw new EmbeddingError({ kind: 'stamp', stamp: 'absent' });
    if (stamp.replace(AROUND_A_HEADER_VALUE, '') !== exchange.stamp) throw new EmbeddingError({ kind: 'stamp', stamp: 'other' });
  }
  const body = await transported(async () => bodyWithin(answer.body, exchange.maxBytes));
  if (body === null) throw new EmbeddingError({ kind: 'response-bound', maxBytes: exchange.maxBytes });
  return body;
}

/** One bounded exchange, one attempt: the body of the answer, or the failure. The deadline is that of the exchange:
 *  the reading of the credential, the request, the answer's headers and the reading of its body. */
export function exchanged(dependencies: EmbeddingDependencies, exchange: Exchange, signal: AbortSignal): Promise<Uint8Array> {
  return withinDeadline(dependencies, exchange.deadlineMs, signal, (requestSignal) => answered(dependencies, exchange, requestSignal));
}

/** The text of an answer's body as strict UTF-8; null for bytes that are none. */
export function utf8Text(bytes: Uint8Array): string | null {
  try {
    return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
  } catch {
    return null;
  }
}
