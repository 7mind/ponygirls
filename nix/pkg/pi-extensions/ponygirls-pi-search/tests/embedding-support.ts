// What the tests of the embedding client share: a configuration of each kind, a scripted transport, a clock that
// moves when a test says so, a server on the loopback interface, and the reading of a failure.
import assert from 'node:assert/strict';
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import { inspect } from 'node:util';
import {
  EmbeddingError, type DeadlineTimer, type EmbeddingConfiguration, type EmbeddingDependencies, type EmbeddingFailure,
  type EmbeddingManifest, type HttpAnswer, type HttpRequest,
} from '../src/index.ts';

export const CREDENTIAL = 'credential-7f3k9q2w-of-the-tests';
export const CREDENTIAL_FILE = '/credentials/embedding';
export const OPERATION_URL = 'http://embedding.test:8000/v1/embeddings';
export const MANIFEST_URL = 'http://embedding.test:8000/v1/embeddings/manifest';
export const NEVER_ABORTED = new AbortController().signal;

/** A manifest of four dimensions as a service reports it. */
export const REPORTED: EmbeddingManifest = {
  space: { model: 'synthetic/model', revision: 'r1', dimensions: 4, sendDimensions: false, queryPrefix: 'query: ', documentPrefix: 'document: ', normalization: 'cosine' },
  details: { name: 'Synthetic', weights: 'a'.repeat(64), runtime: 'none', dtype: 'float32', pooling: 'mean', maxInputTokens: 512, nativeDimensions: 8, matryoshka: [8, 4] },
};

const BOUNDS = { deadlineMs: 5000, maxBatch: 8, maxInputBytes: 4096, maxRequestBytes: 65536, maxResponseBytes: 1048576 } as const;

export function reportedConfiguration(changes: Partial<EmbeddingConfiguration>): EmbeddingConfiguration {
  return {
    operationUrl: OPERATION_URL, credentialFile: CREDENTIAL_FILE, manifestUrl: MANIFEST_URL,
    model: null, revision: null, dimensions: null, sendDimensions: null, queryPrefix: null, documentPrefix: null, normalization: null,
    ...BOUNDS, ...changes,
  };
}

export function declaredConfiguration(changes: Partial<EmbeddingConfiguration>): EmbeddingConfiguration {
  return { operationUrl: OPERATION_URL, credentialFile: CREDENTIAL_FILE, manifestUrl: null, ...REPORTED.space, ...BOUNDS, ...changes };
}

/** The failure a call ends with. No part of the thrown value may hold the credential. */
export async function failureOf(call: Promise<unknown>): Promise<EmbeddingFailure> {
  try {
    await call;
  } catch (error) {
    assert.ok(error instanceof EmbeddingError, `not an EmbeddingError: ${inspect(error)}`);
    const shown = [inspect(error, { depth: null, showHidden: true }), String(error.stack), error.message, JSON.stringify(error.reason)].join('\n');
    assert.ok(!shown.includes(CREDENTIAL), 'a failure holds the credential');
    return error.reason;
  }
  return assert.fail('the call did not fail');
}

/** The failure a call throws at once. */
export function thrownBy(call: () => unknown): EmbeddingFailure {
  try {
    call();
  } catch (error) {
    assert.ok(error instanceof EmbeddingError, `not an EmbeddingError: ${inspect(error)}`);
    return error.reason;
  }
  return assert.fail('the call did not throw');
}

export interface SentRequest {
  readonly url: string;
  readonly method: string;
  readonly headers: ReadonlyMap<string, string>;
  readonly body: string | null;
  readonly signal: AbortSignal;
}

/** What a scripted transport answers to one request. */
export type Answering = (request: SentRequest) => HttpAnswer | Promise<HttpAnswer>;

/** A transport that answers by `answering` and keeps the requests that reached it. The credential file holds
 *  `CREDENTIAL` and a line feed. The timer never runs its action. */
export function scripted(answering: Answering): { readonly dependencies: EmbeddingDependencies; readonly sent: SentRequest[] } {
  const sent: SentRequest[] = [];
  const dependencies: EmbeddingDependencies = {
    fetch: async (url: string, request: HttpRequest) => {
      const seen: SentRequest = { url, method: request.method, headers: new Map(request.headers.map(([name, value]) => [name.toLowerCase(), value])), body: request.body, signal: request.signal };
      sent.push(seen);
      return answering(seen);
    },
    readCredentialFile: async (path: string) => {
      assert.equal(path, CREDENTIAL_FILE);
      return new TextEncoder().encode(`${CREDENTIAL}\n`);
    },
    timer: { now: () => 0, schedule: () => () => undefined },
  };
  return { dependencies, sent };
}

/** An answer of JSON, under the stamp where one is given. */
export function answer(status: number, body: string, stamp: string | null): HttpAnswer {
  return new Response(body, { status, headers: stamp === null ? [['Content-Type', 'application/json']] : [['Content-Type', 'application/json'], ['X-Embedding-Space', stamp]] });
}

/** A unit vector of `dimensions` places that names `number`: no two numbers give the same one. */
export function vectorOf(number: number, dimensions: number): number[] {
  const raw = Array.from({ length: dimensions }, (_unused, place) => (place === 0 ? number + 1 : 1));
  const norm = Math.hypot(...raw);
  return raw.map((value) => value / norm);
}

export interface EmbeddingEntry { readonly index: number; readonly embedding: readonly unknown[] }

/** The body of an embedding answer. */
export function embeddingBody(entries: readonly EmbeddingEntry[]): string {
  return JSON.stringify({ object: 'list', data: entries.map((entry) => ({ object: 'embedding', index: entry.index, embedding: entry.embedding })) });
}

/** The `input` of a request's body. */
export function inputsOf(request: SentRequest): string[] {
  assert.ok(request.body !== null);
  const input: unknown = (JSON.parse(request.body) as { input: unknown }).input;
  assert.ok(Array.isArray(input) && input.every((text) => typeof text === 'string'));
  return input as string[];
}

/** A stand-in for the model: the vector of a text is a function of the number at the text's end. */
export function numberAtEnd(text: string): number {
  const digits = /[0-9]+$/.exec(text);
  assert.ok(digits !== null, `no number at the end of ${JSON.stringify(text)}`);
  return Number(digits[0]);
}

interface Scheduled { readonly at: number; readonly action: () => void; cancelled: boolean }

/** A clock that moves only when a test moves it. */
export class ManualTimer implements DeadlineTimer {
  private time = 0;
  private readonly pending: Scheduled[] = [];
  readonly delays: number[] = [];

  now(): number {
    return this.time;
  }

  /** Time that passes while nothing else can run: the clock moves, and no action runs before `advance` is called. */
  block(milliseconds: number): void {
    this.time += milliseconds;
  }

  schedule(delayMs: number, action: () => void): () => void {
    const scheduled: Scheduled = { at: this.time + delayMs, action, cancelled: false };
    this.delays.push(delayMs);
    this.pending.push(scheduled);
    return () => { scheduled.cancelled = true; };
  }

  /** The actions that are still to run. */
  waiting(): number {
    return this.pending.filter((scheduled) => !scheduled.cancelled).length;
  }

  advance(milliseconds: number): void {
    this.time += milliseconds;
    for (const scheduled of this.pending.splice(0)) {
      if (scheduled.cancelled) continue;
      if (scheduled.at <= this.time) scheduled.action();
      else this.pending.push(scheduled);
    }
  }
}

/** Whether a promise has settled once everything that is already due has run. */
export async function settled(promise: Promise<unknown>): Promise<boolean> {
  let done = false;
  promise.then(() => { done = true; }, () => { done = true; });
  await new Promise<void>((resolve) => { setImmediate(resolve); });
  return done;
}

export interface LocalServer { readonly origin: string }

/** Runs `body` against an HTTP server on the loopback interface, which is closed with its connections afterwards. */
export async function withServer(handler: (request: IncomingMessage, response: ServerResponse) => void, body: (server: LocalServer) => Promise<void>): Promise<void> {
  const server = createServer(handler);
  await new Promise<void>((resolve) => { server.listen(0, '127.0.0.1', resolve); });
  try {
    await body({ origin: `http://127.0.0.1:${(server.address() as AddressInfo).port}` });
  } finally {
    server.closeAllConnections();
    await new Promise<void>((resolve) => { server.close(() => resolve()); });
  }
}

/** The whole body of a request to a local server. */
export async function bodyOf(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString('utf8');
}
