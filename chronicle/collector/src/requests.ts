import { decodeUeba, UEBA_MEDIA_TYPE, type BaboonBinCodec } from '../../generated/typescript/BaboonSharedRuntime.js';

/** Why a request failed, as a bounded class taken from local error names and codes only — never response text, URLs
 * or tokens: `timeout:<ms>`, `connection-reset`, `connection-refused`, `network:<CODE>` or `network`. */
export function requestFailure(error: unknown, timeoutMs: number): string {
  if (typeof error === 'object' && error !== null && (error as { name?: unknown }).name === 'TimeoutError') return `timeout:${timeoutMs}`;
  const cause = typeof error === 'object' && error !== null ? (error as { cause?: unknown }).cause : undefined;
  const code = typeof cause === 'object' && cause !== null ? (cause as { code?: unknown }).code : undefined;
  if (code === 'ECONNRESET' || code === 'UND_ERR_SOCKET' || code === 'EPIPE') return 'connection-reset';
  if (code === 'ECONNREFUSED') return 'connection-refused';
  return typeof code === 'string' && /^[A-Z][A-Z0-9_]{1,40}$/.test(code) ? `network:${code}` : 'network';
}
/** fetch on a connection of its own, closed after the answer (`Connection: close`). Every request of the collector to
 * the server goes this way, so no idle keep-alive connection is ever pooled for reuse: the race of a server closing an
 * idle connection just as the next request leaves on it (fetch never resends a POST) cannot occur. A dropped connection
 * stays an ordinary failure. Costs one TCP (and TLS) handshake per request; parts are up to 8 MiB each. */
export function fetchOnNewConnection(url: URL, method: 'GET' | 'POST', token: string, body: Uint8Array<ArrayBuffer> | null, timeoutMs: number): Promise<Response> {
  const headers = new Headers({ Connection: 'close', Authorization: `Bearer ${token}`, Accept: UEBA_MEDIA_TYPE });
  // Fetch announces the actual byte length of a Uint8Array. Commit and abort have no representation at all.
  if (body !== null) headers.set('Content-Type', UEBA_MEDIA_TYPE);
  return fetch(url, { method, headers, body, redirect: 'manual', signal: AbortSignal.timeout(timeoutMs) });
}

/** No service value for a proxy response, a legacy server, or malformed bytes. Transport errors still reach the caller. */
export async function readReply<T>(response: Response, codec: BaboonBinCodec<T>, tooLarge: Error): Promise<T | null> {
  if (response.body === null) return null;
  if (response.headers.get('Content-Type')?.toLowerCase() !== UEBA_MEDIA_TYPE) { await response.body.cancel(); return null; }
  const reader = response.body.getReader(); const chunks: Uint8Array[] = []; let size = 0;
  for (;;) {
    const result = await reader.read(); if (result.done) break;
    size += result.value.byteLength;
    if (size > 65_536) { await reader.cancel(); throw tooLarge; }
    chunks.push(result.value);
  }
  try { return decodeUeba(codec, Buffer.concat(chunks, size)); } catch { return null; }
}
