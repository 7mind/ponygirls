import { CollectorProgressUpdate } from '../../generated/typescript/chronicle/api/CollectorProgressUpdate.js';
import { CollectorProgressAck } from '../../generated/typescript/chronicle/api/CollectorProgressAck.js';
import { encodeUeba } from '../../generated/typescript/BaboonSharedRuntime.js';
import { CollectorError } from './domain.ts';
import { endpointURL, tokenFromFile } from './ingest.ts';
import { fetchOnNewConnection, readReply, requestFailure } from './requests.ts';
import type { Config } from './config.ts';

const MAX_REPORT_BYTES = 65_536;
/** A failed progress report. `reason` is a bounded class (see `requestFailure`, plus `http:<status>`, `ack-too-large`,
 * `invalid-ack`, `not-accepted`, `request-too-large`, `token-unavailable`): never remote content, paths or tokens. */
export class ReportError extends CollectorError {
  constructor(readonly reason: string) { super('report-failed'); }
}
export interface ProgressReporter { report(update: CollectorProgressUpdate): Promise<CollectorProgressAck> }
export class HttpProgressReporter implements ProgressReporter {
  private readonly url: URL;
  constructor(private readonly config: Config) {
    this.url = endpointURL(config.endpoint, config.trustedHTTP); this.url.pathname = '/api/collector/progress';
  }
  async report(update: CollectorProgressUpdate): Promise<CollectorProgressAck> {
    const payload = encodeUeba(CollectorProgressUpdate.binCodec(), update);
    if (payload.byteLength > MAX_REPORT_BYTES) throw new ReportError('request-too-large');
    let token: string;
    try { token = tokenFromFile(this.config.tokenFile); } catch { throw new ReportError('token-unavailable'); }
    const timeoutMs = this.config.uploadTimeoutMs;
    try {
      const response = await fetchOnNewConnection(this.url, 'POST', token, payload, timeoutMs);
      if (!response.ok) { await response.body?.cancel(); throw new ReportError(`http:${response.status}`); }
      const ack = await readReply(response, CollectorProgressAck.binCodec(), new ReportError('ack-too-large'));
      if (ack === null || ack.sequence !== update.sequence || typeof ack.accepted !== 'boolean') throw new ReportError('invalid-ack');
      return ack;
    } catch (error) {
      // Never expose remote response bodies, paths, tokens or exception messages: only the class of the failure.
      throw error instanceof ReportError ? error : new ReportError(requestFailure(error, timeoutMs));
    }
  }
}
