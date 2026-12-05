/** A request as the client makes it. A redirect is never followed. */
export interface HttpRequest {
  readonly method: 'GET' | 'POST';
  readonly headers: readonly (readonly [string, string])[];
  readonly body: string | null;
  readonly signal: AbortSignal;
  readonly redirect: 'manual';
}

export interface HttpAnswerHeaders {
  /** The value of a header, the values of a repeated one joined by a comma and a space; null for none. */
  get(name: string): string | null;
}

export interface HttpAnswer {
  readonly status: number;
  readonly headers: HttpAnswerHeaders;
  /** The body in the bytes that were received, whatever its `Content-Encoding`; null for none. */
  readonly body: AsyncIterable<Uint8Array> | null;
}

/** One HTTP exchange, in the shape of the part of `fetch` that the client uses. Unlike `fetch` it gives the body as
 *  it was received, without decoding a compressed one, so that the bound of an answer is that of the bytes received. */
export type HttpFetch = (url: string, request: HttpRequest) => Promise<HttpAnswer>;

/** Reads the bytes of the regular file at an absolute path. It rejects for a file that is absent, unreadable, not
 *  regular or of more than `maxBytes` bytes. */
export type CredentialFileReader = (path: string, maxBytes: number) => Promise<Uint8Array>;

export interface DeadlineTimer {
  /** The milliseconds of a clock that never goes back. */
  now(): number;
  /** Runs `action` once after `delayMs`, unless the returned function was called before. */
  schedule(delayMs: number, action: () => void): () => void;
}

/** Everything the embedding client touches outside itself. */
export interface EmbeddingDependencies {
  readonly fetch: HttpFetch;
  readonly readCredentialFile: CredentialFileReader;
  readonly timer: DeadlineTimer;
}
