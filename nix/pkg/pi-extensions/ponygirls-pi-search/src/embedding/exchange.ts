import { readCredential } from './credential.ts';
import type { EmbeddingDependencies, HttpAnswer } from './dependencies.ts';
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
  const { timer } = dependencies;
  const request = new AbortController();
  const began = timer.now();
  let cancelTimer = (): void => undefined;
  let onAbort = (): void => undefined;
  const ended = new Promise<never>((_resolve, reject) => {
    cancelTimer = timer.schedule(deadlineMs, () => reject(new EmbeddingError({ kind: 'deadline', deadlineMs })));
    onAbort = () => reject(new EmbeddingError({ kind: 'cancelled' }));
    signal.addEventListener('abort', onAbort);
  });
  const worked = async (): Promise<T> => {
    try {
      return await work(request.signal);
    } finally {
      // No timer runs while the work computes without a pause, so the clock is asked before an outcome is given:
      // work that crossed the deadline is late, whatever it came to.
      if (timer.now() - began >= deadlineMs) throw new EmbeddingError({ kind: 'deadline', deadlineMs });
    }
  };
  try {
    return await Promise.race([worked(), ended]);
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

/** The bytes of a body of at most `maxBytes`; null for a longer one, of which nothing is read after the chunk that
 *  crosses the bound. */
async function bodyWithin(body: AsyncIterable<Uint8Array> | null, maxBytes: number): Promise<Uint8Array | null> {
  if (body === null) return new Uint8Array(0);
  const chunks: Uint8Array[] = [];
  let length = 0;
  for await (const chunk of body) {
    length += chunk.byteLength;
    if (length > maxBytes) return null;
    chunks.push(chunk);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

interface Received {
  readonly status: number;
  readonly stamp: string | null;
  readonly body: HttpAnswer['body'];
}

async function answered(dependencies: EmbeddingDependencies, exchange: Exchange, signal: AbortSignal): Promise<Uint8Array> {
  const credential = await readCredential(dependencies, exchange.credentialFile);
  const headers: (readonly [string, string])[] = [];
  if (exchange.payload !== null) headers.push(['Content-Type', 'application/json']);
  if (credential.length > 0) headers.push(['Authorization', `Bearer ${credential}`]);
  const received = await transported<Received>(async () => {
    const answer = await dependencies.fetch(exchange.url, { method: exchange.payload === null ? 'GET' : 'POST', headers, body: exchange.payload, signal, redirect: 'manual' });
    return { status: answer.status, stamp: answer.headers.get(SPACE_HEADER), body: answer.body };
  });
  const isAnswer = exchange.payload === null
    ? received.status >= GET_ANSWERED_FROM && received.status < GET_ANSWERED_BELOW
    : received.status < POST_ANSWERED_BELOW;
  if (!isAnswer) throw new EmbeddingError({ kind: 'status', status: received.status });
  // The stamp decides before anything of the body is read.
  if (exchange.stamp !== null) {
    if (received.stamp === null) throw new EmbeddingError({ kind: 'stamp', stamp: 'absent' });
    if (received.stamp.replace(AROUND_A_HEADER_VALUE, '') !== exchange.stamp) throw new EmbeddingError({ kind: 'stamp', stamp: 'other' });
  }
  const body = await transported(() => bodyWithin(received.body, exchange.maxBytes));
  if (body === null) throw new EmbeddingError({ kind: 'response-bound', maxBytes: exchange.maxBytes });
  return body;
}

/** One bounded exchange, one attempt: what `decoded` makes of the answer's body, or the failure. The deadline is
 *  that of the whole of it, the reading of the credential and `decoded` included. */
export function exchanged<T>(dependencies: EmbeddingDependencies, exchange: Exchange, signal: AbortSignal, decoded: (body: Uint8Array) => T): Promise<T> {
  return withinDeadline(dependencies, exchange.deadlineMs, signal, async (requestSignal) => decoded(await answered(dependencies, exchange, requestSignal)));
}

/** The text of an answer's body as strict UTF-8; null for bytes that are none. */
export function utf8Text(bytes: Uint8Array): string | null {
  try {
    return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
  } catch {
    return null;
  }
}
