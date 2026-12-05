import { readCredential } from './credential.ts';
import type { EmbeddingDependencies, HttpAnswer } from './dependencies.ts';
import { EmbeddingError } from './errors.ts';

/** The header of an embedding answer that names the id of the manifest its vectors were made under. */
export const SPACE_HEADER = 'X-Embedding-Space';

// The white space around a header's value on the wire is no part of the value; Node's `fetch` keeps what follows it.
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

/** Runs `work` until it ends, the deadline passes or the caller cancels, whichever is first. The signal given to
 *  `work` is aborted when the run ends, so that nothing of an abandoned request stays open. */
async function withinDeadline<T>(dependencies: EmbeddingDependencies, deadlineMs: number, signal: AbortSignal, work: (signal: AbortSignal) => Promise<T>): Promise<T> {
  if (signal.aborted) throw new EmbeddingError({ kind: 'cancelled' });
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

async function bodyWithin(answer: HttpAnswer, maxBytes: number): Promise<Uint8Array> {
  if (answer.body === null) return new Uint8Array(0);
  const reader = answer.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    length += value.byteLength;
    // Nothing is read after the chunk that crosses the bound; the request is aborted when the exchange ends.
    if (length > maxBytes) throw new EmbeddingError({ kind: 'response-bound', maxBytes });
    chunks.push(value);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

async function answered(dependencies: EmbeddingDependencies, exchange: Exchange, signal: AbortSignal): Promise<Uint8Array> {
  const credential = await readCredential(dependencies, exchange.credentialFile);
  const headers: (readonly [string, string])[] = [];
  if (exchange.payload !== null) headers.push(['Content-Type', 'application/json']);
  if (credential.length > 0) headers.push(['Authorization', `Bearer ${credential}`]);
  try {
    const answer = await dependencies.fetch(exchange.url, { method: exchange.payload === null ? 'GET' : 'POST', headers, body: exchange.payload, signal, redirect: 'manual' });
    const isAnswer = exchange.payload === null
      ? answer.status >= GET_ANSWERED_FROM && answer.status < GET_ANSWERED_BELOW
      : answer.status < POST_ANSWERED_BELOW;
    if (!isAnswer) throw new EmbeddingError({ kind: 'status', status: answer.status });
    // The stamp decides before anything of the body is read.
    if (exchange.stamp !== null) {
      const stamp = answer.headers.get(SPACE_HEADER);
      if (stamp === null) throw new EmbeddingError({ kind: 'stamp', stamp: 'absent' });
      if (stamp.replace(AROUND_A_HEADER_VALUE, '') !== exchange.stamp) throw new EmbeddingError({ kind: 'stamp', stamp: 'other' });
    }
    return await bodyWithin(answer, exchange.maxBytes);
  } catch (error) {
    // Whatever else a transport throws may name the request, so nothing of it is passed on.
    throw error instanceof EmbeddingError ? error : new EmbeddingError({ kind: 'transport' });
  }
}

/** One bounded exchange, one attempt: the body of the answer, or the failure. */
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
