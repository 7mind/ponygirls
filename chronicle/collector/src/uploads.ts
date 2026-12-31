import { CollectorError } from './domain.ts';
import { endpointURL, tokenFromFile, UploadError, validateReceipt } from './ingest.ts';
import type { Config } from './config.ts';
import { fetchOnNewConnection, readReply } from './requests.ts';
import { UploadOpen } from '../../generated/typescript/chronicle/api/UploadOpen.js';
import { UploadState } from '../../generated/typescript/chronicle/api/UploadState.js';
import { UploadLimits } from '../../generated/typescript/chronicle/api/UploadLimits.js';
import { UploadPhase_values } from '../../generated/typescript/chronicle/api/UploadPhase.js';
import { IngestReceipt } from '../../generated/typescript/chronicle/api/IngestReceipt.js';
import { Failure } from '../../generated/typescript/chronicle/api/Failure.js';
import { BaboonCodecContext, encodeUeba, type BaboonBinCodec } from '../../generated/typescript/BaboonSharedRuntime.js';

/** The server answers the probe with 404 and no `Failure` body: it predates the part-upload API. */
export const SERVER_UPLOAD_UNSUPPORTED = 'server-upload-unsupported';
/** The part-upload API (append-only ingest spec §4.2): probe, open, status, part, commit, abort. */
export interface Uploader {
  probe(): Promise<UploadLimits>;
  open(open: UploadOpen): Promise<UploadState>;
  /** null when the server does not know the attempt. */
  status(uploadId: string): Promise<UploadState | null>;
  part(uploadId: string, body: Uint8Array<ArrayBuffer>, large: boolean): Promise<UploadState>;
  commit(uploadId: string): Promise<IngestReceipt>;
  abort(uploadId: string): Promise<UploadState>;
}
/** The server holds a large part for up to this long while it waits for the admission permit (spec §4.4). */
export const LARGE_PART_ADMISSION_WAIT_MS = 30_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const HEX_SHA256 = /^[0-9a-f]{64}$/;
const count = (value: number): boolean => Number.isSafeInteger(value) && value >= 0;
const validLimits = (limits: UploadLimits): boolean => [limits.maxPartBytes, limits.maxLargePartBytes, limits.maxRecordBytes, limits.maxRawBytes].every(size => size >= 1n) && count(limits.maxMessages);
/** Only the local spool keeps the last successful probe as JSON. */
export function decodeLimits(value: unknown): UploadLimits {
  let limits: UploadLimits;
  try { limits = UploadLimits.jsonCodec().decode(BaboonCodecContext.Default, value); } catch { throw new UploadError('invalid-upload-response', false, false); }
  return validateLimits(limits);
}
function validateLimits(limits: UploadLimits): UploadLimits {
  if (!validLimits(limits)) throw new UploadError('invalid-upload-response', false, false);
  return limits;
}
function validateState(state: UploadState): UploadState {
  if (!UUID.test(state.uploadId) || !UUID.test(state.requestId) || !UploadPhase_values.includes(state.phase) || typeof state.append !== 'boolean'
    || !count(state.receivedParts) || state.receivedRawBytes < 0n || !count(state.receivedMessages) || (state.lastPartSha256 !== undefined && !HEX_SHA256.test(state.lastPartSha256))
    || !Number.isSafeInteger(state.expiresInSeconds) || (state.failure !== undefined && typeof state.failure !== 'string') || !validLimits(state.limits)) throw new UploadError('invalid-upload-response', false, false);
  if (state.receipt !== undefined) validateReceipt(state.receipt);
  return state;
}
/** Server failure codes the collector acts on (spec §4.3); others are rejections. */
const CONFLICT_CODES: Record<string, string> = { conflict: 'upload-conflict', 'base-mismatch': 'base-mismatch', 'upload-busy': 'upload-busy', 'content-mismatch': 'content-mismatch', 'upload-expired': 'upload-expired' };
function failure(status: number, body: Failure | null): UploadError {
  const code = body?.code ?? null;
  if (status === 404) return code === null ? new UploadError(SERVER_UPLOAD_UNSUPPORTED, false, false) : new UploadError('upload-not-found', false, false);
  if (status === 401 || status === 403) return new UploadError('unauthorized', false, false);
  if (status === 409 && code !== null && Object.hasOwn(CONFLICT_CODES, code)) return new UploadError(CONFLICT_CODES[code]!, code === 'upload-busy', code === 'conflict');
  if (status === 410) return new UploadError('upload-gone', false, false);
  // The server's record cap (agreed with U6) and its declared-size limits; any other 413 is an ordinary failure.
  if (status === 413 && code === 'record-too-large') return new UploadError('record-too-large', false, false);
  if (status === 413 && code === 'too-large') return new UploadError('upload-too-large', false, false);
  if (status === 413) return new UploadError('http-413', true, false);
  if (status === 408 || status === 429 || status >= 500) return new UploadError(`http-${status}`, true, false);
  return new UploadError(code !== null && /^[a-z][a-z0-9-]{0,63}$/.test(code) ? `protocol-rejected:${code}` : `protocol-rejected:http-${status}`, false, false);
}
export class HttpUploader implements Uploader {
  private readonly base: URL;
  constructor(private readonly config: Config) { this.base = endpointURL(config.endpoint, config.trustedHTTP); this.base.pathname = '/api/ingest/uploads'; }
  private url(...segments: string[]): URL { const url = new URL(this.base); url.pathname = [url.pathname, ...segments.map(encodeURIComponent)].join('/'); return url; }
  private async request<T>(method: 'GET' | 'POST', url: URL, codec: BaboonBinCodec<T>, body: Uint8Array<ArrayBuffer> | null = null, large = false): Promise<T> {
    const token = tokenFromFile(this.config.tokenFile);
    try {
      const timeout = this.config.uploadTimeoutMs + (large ? LARGE_PART_ADMISSION_WAIT_MS : 0);
      const response = await fetchOnNewConnection(url, method, token, body, timeout);
      const tooLarge = new UploadError('upload-response-too-large', false, false);
      // A proxy's error page cannot supply a service failure code or trigger a replan.
      if (!response.ok) throw failure(response.status, await readReply(response, Failure.binCodec(), tooLarge));
      const value = await readReply(response, codec, tooLarge);
      if (value === null) throw new UploadError('invalid-upload-response', false, false);
      return value;
    } catch (error) { throw error instanceof UploadError ? error : new UploadError('network-failed', true, false); }
  }
  async probe(): Promise<UploadLimits> { return validateLimits(await this.request('GET', this.base, UploadLimits.binCodec())); }
  async open(open: UploadOpen): Promise<UploadState> {
    let body: Uint8Array<ArrayBuffer>;
    try { body = encodeUeba(UploadOpen.binCodec(), open); } catch { throw new UploadError('protocol-rejected', false, false); }
    return validateState(await this.request('POST', this.base, UploadState.binCodec(), body));
  }
  async status(uploadId: string): Promise<UploadState | null> {
    try { return validateState(await this.request('GET', this.url(uploadId), UploadState.binCodec())); }
    catch (error) { if (error instanceof CollectorError && error.code === 'upload-not-found') return null; throw error; }
  }
  async part(uploadId: string, body: Uint8Array<ArrayBuffer>, large: boolean): Promise<UploadState> {
    return validateState(await this.request('POST', this.url(uploadId, 'parts'), UploadState.binCodec(), body, large));
  }
  async commit(uploadId: string): Promise<IngestReceipt> { return validateReceipt(await this.request('POST', this.url(uploadId, 'commit'), IngestReceipt.binCodec())); }
  async abort(uploadId: string): Promise<UploadState> { return validateState(await this.request('POST', this.url(uploadId, 'abort'), UploadState.binCodec())); }
}
