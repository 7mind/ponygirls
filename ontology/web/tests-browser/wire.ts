import assert from 'node:assert/strict';
import type { Request, Response, Route } from 'playwright-core';
import { encodeUeba, UEBA_MEDIA_TYPE } from '../../generated/typescript/BaboonSharedRuntime.js';
import { wirePlan } from '../../generated/typescript/GeneratedWirePlan.js';
import { WireValidation, type Message } from '../src/wire-validation.js';

export const validation = new WireValidation(wirePlan);

const limit = 4 * 1024 * 1024;

export function requestBytes(request: Request): Buffer | null {
  const headers = request.headers();
  assert.equal(headers.accept, UEBA_MEDIA_TYPE);
  assert.equal(headers['x-ontology-version'], '0.1.0');
  const body = request.postDataBuffer();
  if (request.method() === 'GET') assert.equal(body, null);
  else {
    assert.equal(headers['content-type'], UEBA_MEDIA_TYPE);
    assert(body !== null && body.length <= limit);
  }
  return body;
}

export function decode<T>(message: Message<T>, bytes: Uint8Array | null | undefined): T {
  assert(bytes && bytes.byteLength <= limit);
  return validation.decode(message, bytes);
}

export async function readReply<T>(response: Response, message: Message<T>): Promise<T> {
  assert.equal(response.headers()['content-type'], UEBA_MEDIA_TYPE);
  assert.equal(response.headers()['x-ontology-version'], '0.1.0');
  return decode(message, await response.body());
}

export function reply<T>(route: Route, message: Message<T>, value: T, status: number): Promise<void> {
  return route.fulfill({ status, contentType: UEBA_MEDIA_TYPE, body: Buffer.from(encodeUeba(message.binCodec(), value)),
    headers: { 'Cache-Control': 'no-store', 'X-Ontology-Version': '0.1.0' } });
}
