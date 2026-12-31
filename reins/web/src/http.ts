import { ACCOUNT_RESPONSE_LIMIT, decodeAccountResponse } from '../../account/account-ueba.js';
import { UEBA_MEDIA_TYPE } from '../../generated/typescript/BaboonSharedRuntime.js';
import type { User } from './model.js';

const ACCOUNT_API = '/api/account/v1';
export const HTTP_MS = 15_000;

// Bound the decoded stream too: Content-Length may be absent, or for compressed data.
export async function body(response: Response, limit: number): Promise<Uint8Array> {
  const type = response.headers.get('Content-Type');
  if ((limit === 0 ? type !== null : type?.toLowerCase() !== UEBA_MEDIA_TYPE) || Number(response.headers.get('Content-Length')) > limit) {
    await response.body?.cancel();
    throw new Error('Invalid Reins response');
  }
  const reader = response.body?.getReader();
  if (!reader) return new Uint8Array();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    length += value.byteLength;
    if (length > limit) {
      await reader.cancel();
      throw new Error('Oversized Reins response');
    }
    chunks.push(value);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return bytes;
}

/** Never bind a new connection to a previous account or to a proxy's reply. */
export async function account(page: Window & typeof globalThis): Promise<User | null> {
  const response = await page.fetch(ACCOUNT_API, { headers: { Accept: UEBA_MEDIA_TYPE, 'X-Account-Request': '1' },
    credentials: 'same-origin', cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(HTTP_MS) });
  const value = decodeAccountResponse('GET', ACCOUNT_API, response.status, await body(response, ACCOUNT_RESPONSE_LIMIT));
  if (response.status === 401) return null;
  if (!response.ok) throw new Error('Account check unavailable');
  const user = value['user'] as User;
  return user.id && user.actor ? user : null;
}
