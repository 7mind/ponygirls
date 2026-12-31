import { decodeUeba, UEBA_MEDIA_TYPE, type BaboonBinCodec } from '../../../generated/typescript/BaboonSharedRuntime.ts';

// Like the CLI, the dashboard reads only bounded metadata replies here, never a raw file.
const MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
export const acceptUeba = { Accept: UEBA_MEDIA_TYPE } as const;
export function isUeba(response: Response): boolean { return response.headers.get('Content-Type')?.toLowerCase() === UEBA_MEDIA_TYPE; }
export async function boundedBytes(response: Response): Promise<Uint8Array<ArrayBuffer>> {
  if (response.body === null) return new Uint8Array();
  if (Number(response.headers.get('Content-Length')) > MAX_RESPONSE_BYTES) {
    await response.body.cancel().catch(() => {});
    throw new Error('Response exceeded the configured byte limit');
  }
  const reader = response.body.getReader(), chunks: Uint8Array[] = [];
  let length = 0;
  try {
    for (;;) {
      const chunk = await reader.read();
      if (chunk.done) break;
      length += chunk.value.byteLength;
      if (length > MAX_RESPONSE_BYTES) throw new Error('Response exceeded the configured byte limit');
      chunks.push(chunk.value);
    }
  } finally { await reader.cancel().catch(() => {}); }
  const result = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { result.set(chunk, offset); offset += chunk.byteLength; }
  return result;
}
export async function responseBytes(response: Response): Promise<Uint8Array<ArrayBuffer>> {
  if (!isUeba(response)) {
    await response.body?.cancel().catch(() => {});
    throw new Error('Invalid UEBA response');
  }
  return boundedBytes(response);
}
export async function readUeba<T>(response: Response, codec: BaboonBinCodec<T>): Promise<T> {
  const bytes = await responseBytes(response);
  try { return decodeUeba(codec, bytes); } catch { throw new Error('Invalid UEBA response'); }
}
