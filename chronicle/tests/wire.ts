import assert from 'node:assert/strict';
import type WebSocket from 'ws';
import * as A from '../generated/typescript/chronicle/api/index.js';
import { encodeUeba, decodeUeba, UEBA_MEDIA_TYPE } from '../generated/typescript/BaboonSharedRuntime.js';

export function rpcRequest(id: string, operation: A.Operation): Uint8Array<ArrayBuffer> {
  return operation instanceof A.Operation_Hello
    ? encodeUeba(A.ArchiveHelpOffer.binCodec(), new A.ArchiveHelpOffer(id, operation, false))
    : encodeUeba(A.ClientEnvelope.binCodec(), new A.ClientEnvelope(id, operation));
}

export function rpcResponse(data: WebSocket.RawData, binary: boolean): A.ServerEnvelope {
  assert.ok(binary && Buffer.isBuffer(data), 'expected a binary server envelope');
  return decodeUeba(A.ServerEnvelope.binCodec(), data);
}

export function loginBody(origin: string, login: string, password: string): RequestInit {
  return { method: 'POST', headers: { Origin: origin, Accept: UEBA_MEDIA_TYPE, 'Content-Type': UEBA_MEDIA_TYPE },
    body: encodeUeba(A.LoginRequest.binCodec(), new A.LoginRequest(login, password)) };
}

export async function checkLogin(response: Response): Promise<void> {
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('Content-Type'), UEBA_MEDIA_TYPE);
  decodeUeba(A.LoginResponse.binCodec(), new Uint8Array(await response.arrayBuffer()));
}
