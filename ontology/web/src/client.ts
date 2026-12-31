import { UEBA_MEDIA_TYPE } from '../../generated/typescript/BaboonSharedRuntime.js';
import { Failure, QueryLimitsResult } from './contracts.js';
import { WireValidation, type Message } from './wire-validation.js';

export class ApiFailure extends Error {
  constructor(readonly code: string) { super(code.replaceAll('-', ' ')); }
}
export type OperationName = 'login' | 'logout' | 'whoami' | 'limits' | 'scopes' | 'find' | 'read' | 'sources' | 'status' | 'present' | 'judge' | 'judgments' | 'apply' | 'ingest';
const API_VERSION = '0.1.0';
const MAX_WIRE_BYTES = 4 * 1024 * 1024;
const REQUEST_DEADLINE_MS = 30_000;

async function responseBytes(response: Response): Promise<Uint8Array> {
  if (response.headers.get('Content-Type')?.toLowerCase() !== UEBA_MEDIA_TYPE || response.headers.get('X-Ontology-Version') !== API_VERSION) {
    void response.body?.cancel().catch(() => {});
    throw new ApiFailure('invalid-response');
  }
  if (response.body === null) throw new ApiFailure('empty-response');
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  try {
    for (;;) {
      const part = await reader.read();
      if (part.done) break;
      length += part.value.byteLength;
      if (length > MAX_WIRE_BYTES) {
        await reader.cancel();
        throw new ApiFailure('response-too-large');
      }
      chunks.push(part.value);
    }
  } finally { reader.releaseLock(); }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.length; }
  return bytes;
}
export class ApiClient {
  private actor: string | null = null;
  constructor(private readonly fetcher: typeof fetch, private readonly validation: WireValidation) {}
  setActor(actor: string | null): void { this.actor = actor; }
  async pageLimit(preferred: number, signal: AbortSignal): Promise<number> {
    if (!Number.isSafeInteger(preferred) || preferred < 1) throw new ApiFailure('invalid-request');
    const limits = await this.get('limits', QueryLimitsResult, signal);
    if (limits.maxPageRecords < 1) throw new ApiFailure('invalid-response');
    return Math.min(preferred, limits.maxPageRecords);
  }
  async get<T>(operation: OperationName, output: Message<T>, signal: AbortSignal): Promise<T> {
    return this.request(operation, undefined, output, signal);
  }
  async post<I, O>(operation: OperationName, value: I, input: Message<I>, output: Message<O>, signal: AbortSignal): Promise<O> {
    let body: Uint8Array<ArrayBuffer>;
    try { body = this.validation.encode(input, value); }
    catch { throw new ApiFailure('invalid-request'); }
    if (body.byteLength > MAX_WIRE_BYTES) throw new ApiFailure('request-too-large');
    return this.request(operation, body, output, signal);
  }
  private async request<T>(operation: OperationName, body: Uint8Array<ArrayBuffer> | undefined, output: Message<T>, signal: AbortSignal): Promise<T> {
    const headers = new Headers({ Accept: UEBA_MEDIA_TYPE, 'X-Ontology-Version': API_VERSION });
    if (body !== undefined) headers.set('Content-Type', UEBA_MEDIA_TYPE);
    if (this.actor !== null) headers.set('X-Ontology-Actor', this.actor);
    const options: RequestInit = {
      method: body === undefined ? 'GET' : 'POST', headers,
      credentials: 'same-origin', redirect: 'error', cache: 'no-store',
      signal: AbortSignal.any([signal, AbortSignal.timeout(REQUEST_DEADLINE_MS)]),
    };
    if (body !== undefined) options.body = body;
    const response = await this.fetcher(`/api/v1/${operation}`, options);
    const bytes = await responseBytes(response);
    let code: string;
    try {
      if (response.ok) return this.validation.decode(output, bytes);
      code = this.validation.decode(Failure, bytes).code;
    } catch { throw new ApiFailure('invalid-response'); }
    throw new ApiFailure(/^[a-z][a-z0-9-]{0,63}$/.test(code) ? code : 'request-failed');
  }
}
