import { basename } from 'node:path';
import { FileSecretReader } from './runtime-privacy.ts';
import { IngestRequest, IngestRequest_JsonCodec } from '../../generated/typescript/chronicle/api/IngestRequest.js';
import { IngestReceipt } from '../../generated/typescript/chronicle/api/IngestReceipt.js';
import { SourceIdentity } from '../../generated/typescript/chronicle/api/SourceIdentity.js';
import { SourceFormat } from '../../generated/typescript/chronicle/api/SourceFormat.js';
import { Completion } from '../../generated/typescript/chronicle/api/Completion.js';
import { Metadata } from '../../generated/typescript/chronicle/api/Metadata.js';
import { Message } from '../../generated/typescript/chronicle/api/Message.js';
import { RawFile } from '../../generated/typescript/chronicle/api/RawFile.js';
import { BaboonCodecContext, encodeUeba } from '../../generated/typescript/BaboonSharedRuntime.js';
import { CollectorError, hash, type Format, type ParsedMetadata, type ParsedTranscript } from './domain.ts';
import type { Config } from './config.ts';
import { fetchOnNewConnection, readReply } from './requests.ts';

export interface Ingester { send(payload: string): Promise<IngestReceipt> }
export class UploadError extends CollectorError {
  readonly retryable: boolean; readonly conflict: boolean;
  constructor(code: string, retryable: boolean, conflict: boolean) { super(code); this.retryable = retryable; this.conflict = conflict; }
}
const FORMATS: Record<Format, SourceFormat> = { pi: SourceFormat.Pi, claude: SourceFormat.Claude, codex: SourceFormat.Codex, agy: SourceFormat.AntigravityCli };
const PI_RESTORATION_FILE = /^restored-[0-9a-f]{8}-[0-9a-f]{8}\.jsonl$/;
export function sourceIdentity(namespace: string, rootId: string, format: Format, transcript: Pick<ParsedTranscript, 'producerId' | 'subagentId'>, sourcePath: string): SourceIdentity {
  const filename = basename(sourcePath.replaceAll('\\', '/'));
  const episodeNamespace = format === 'pi' && PI_RESTORATION_FILE.test(filename)
    ? `${namespace}/pi-restored/${hash(filename.slice(0, -'.jsonl'.length))}` : namespace;
  return new SourceIdentity(episodeNamespace, rootId, FORMATS[format], transcript.producerId, transcript.subagentId ?? undefined);
}
export function sourceKey(source: SourceIdentity): string {
  return hash(JSON.stringify([source.collectorNamespace, source.discoveryRootId, source.format, source.producerSessionId, source.subagentId ?? null]));
}
/** The revision metadata both protocols declare. */
export function revisionMetadata(source: SourceIdentity, meta: ParsedMetadata): Metadata {
  const tags = meta.gitRemoteObserved ? ['collector-observed-current-git-remote'] : [];
  if (source.format === SourceFormat.Pi && source.subagentId !== undefined) tags.push('subagent');
  return new Metadata(meta.title, meta.project ?? undefined, meta.workdir ?? undefined, meta.gitRemote ?? undefined, meta.gitBranch ?? undefined, meta.gitCommit ?? undefined, source.format, meta.model ?? undefined, meta.startedAt ?? undefined, undefined, tags);
}
/** The durable local representation, covered by the payload digest and origin/evidence bindings. */
export function encodeSnapshot(requestId: string, source: SourceIdentity, revision: number, transcript: ParsedTranscript, logicalPath: string): string {
  const request = new IngestRequest(requestId, source, revision, hash(transcript.raw), Completion.Quiescent, transcript.redacted,
    revisionMetadata(source, transcript.metadata),
    transcript.messages.map(message => new Message(message.id, message.parentId ?? undefined, message.role, message.text, message.timestamp ?? undefined, message.recordIndex)),
    [new RawFile(logicalPath, hash(transcript.raw), transcript.raw)]);
  return JSON.stringify(IngestRequest_JsonCodec.instance.encode(BaboonCodecContext.Default, request));
}

export function endpointURL(endpoint: string, trustedHTTP: boolean): URL {
  let url: URL;
  try { url = new URL(endpoint); } catch { throw new CollectorError('invalid-endpoint'); }
  if (url.username !== '' || url.password !== '' || url.search !== '' || url.hash !== '') throw new CollectorError('endpoint-credentials-forbidden');
  if (url.protocol !== 'https:' && !(url.protocol === 'http:' && (trustedHTTP || ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)))) throw new CollectorError('insecure-endpoint');
  if (url.pathname !== '/' && url.pathname !== '/api/ingest') throw new CollectorError('invalid-endpoint-path');
  url.pathname = '/api/ingest'; return url;
}
export function tokenFromFile(path: string): string {
  try {
    const token = new FileSecretReader().read(path).trim();
    if (token.length === 0 || /\s/.test(token)) throw new CollectorError('invalid-token-file');
    return token;
  } catch { throw new UploadError('token-file-unavailable', false, false); }
}
// The server refused the request body as too large; resending the same bytes cannot succeed.
export const SERVER_PAYLOAD_TOO_LARGE = 'server-payload-too-large';
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
/** Send the stored DTO, not a reconstruction from the current file. The binary writer rejects non-scalar strings
 * (including pre-normalization surrogates) rather than silently changing the content bound to this request ID. */
export function encodeIngest(payload: string): Uint8Array<ArrayBuffer> {
  try {
    const request = IngestRequest_JsonCodec.instance.decode(BaboonCodecContext.Default, JSON.parse(payload) as unknown);
    return encodeUeba(IngestRequest.binCodec(), request);
  } catch { throw new UploadError('protocol-rejected', false, false); }
}
/** A receipt with well-formed identifiers, or `invalid-receipt`. */
export function validateReceipt(receipt: IngestReceipt | null): IngestReceipt {
  if (receipt === null || !UUID.test(receipt.requestId) || !UUID.test(receipt.sessionId) || !UUID.test(receipt.jobId) || !Number.isSafeInteger(receipt.revision) || receipt.revision < 1) throw new UploadError('invalid-receipt', false, false);
  return receipt;
}
export class HttpIngester implements Ingester {
  private readonly url: URL; private readonly config: Config;
  constructor(config: Config) { this.config = config; this.url = endpointURL(config.endpoint, config.trustedHTTP); }
  async send(payload: string): Promise<IngestReceipt> {
    const token = tokenFromFile(this.config.tokenFile);
    const body = encodeIngest(payload);
    if (body.byteLength > this.config.maxPayloadBytes) throw new UploadError('payload-too-large', false, false);
    try {
      const response = await fetchOnNewConnection(this.url, 'POST', token, body, this.config.uploadTimeoutMs);
      if (!response.ok) {
        await response.body?.cancel();
        if (response.status === 409) throw new UploadError('cas-conflict', false, true);
        if (response.status === 401 || response.status === 403) throw new UploadError('unauthorized', false, false);
        if (response.status === 413) throw new UploadError(SERVER_PAYLOAD_TOO_LARGE, false, false);
        if (response.status === 408 || response.status === 429 || response.status >= 500) throw new UploadError(`http-${response.status}`, true, false);
        throw new UploadError('protocol-rejected', false, false);
      }
      return validateReceipt(await readReply(response, IngestReceipt.binCodec(), new UploadError('receipt-too-large', false, false)));
    } catch (error) { throw error instanceof UploadError ? error : new UploadError('network-failed', true, false); }
  }
}
