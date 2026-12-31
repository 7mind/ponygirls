import assert from 'node:assert/strict';
import { encodeAccountRequest, decodeAccountResponse } from '../web/.cache/test/account/account-ueba.js';
import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../web/.cache/test/generated/typescript/BaboonSharedRuntime.js';
import { ClientFrame, NetworkRequest, NetworkStatus, ServerFrame, VersionInfo } from '../web/.cache/test/generated/typescript/reins/api/index.js';

export const protocol = `reins.ueba.${ClientFrame.BaboonDomainVersion}`;
export const account = '/api/account/v1';
export const network = '/api/v1/network';
export const accepts = { accept: UEBA_MEDIA_TYPE };
export const writes = { ...accepts, 'content-type': UEBA_MEDIA_TYPE };

export function encode(path, input) {
  return path === network ? encodeUeba(NetworkRequest.binCodec(), input) : encodeAccountRequest('POST', path, input);
}

export function decode(method, path, status, type, data) {
  assert.equal(type, UEBA_MEDIA_TYPE);
  const bytes = new Uint8Array(data);
  if (path === network) return decodeUeba(NetworkStatus.binCodec(), bytes);
  if (path === '/api/versions') return decodeUeba(VersionInfo.binCodec(), bytes);
  return decodeAccountResponse(method, path, status, bytes);
}

export function post(base, path, input, headers) {
  return fetch(base + path, { method: 'POST', redirect: 'error', signal: AbortSignal.timeout(5000),
    headers: { origin: base, ...writes, 'x-account-request': '1', ...headers }, body: encode(path, input) });
}

export async function read(response, method = 'POST') {
  return decode(method, new URL(response.url).pathname, response.status, response.headers.get('content-type'), await response.arrayBuffer());
}

export function encoded(frame) { return encodeUeba(ClientFrame.binCodec(), frame); }
export function received(data) {
  assert.ok(data instanceof ArrayBuffer);
  assert.ok(data.byteLength <= 1024 * 1024);
  return decodeUeba(ServerFrame.binCodec(), new Uint8Array(data));
}
