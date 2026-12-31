import assert from 'node:assert/strict';
import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '@ponygirls/chronicle-api/BaboonSharedRuntime.js';
import { IngestRequest } from '@ponygirls/chronicle-api/chronicle/api/IngestRequest.js';
import { IngestReceipt } from '@ponygirls/chronicle-api/chronicle/api/IngestReceipt.js';

export async function readIngest(req) {
  assert.equal(req.method, 'POST'); assert.equal(req.url, '/api/ingest');
  assert.equal(req.headers.accept, UEBA_MEDIA_TYPE); assert.equal(req.headers['content-type'], UEBA_MEDIA_TYPE);
  const chunks = []; for await (const chunk of req) chunks.push(chunk);
  const bytes = Buffer.concat(chunks);
  assert.equal(Number(req.headers['content-length']), bytes.length);
  return { bytes, request: decodeUeba(IngestRequest.binCodec(), bytes) };
}

export function ack(request) {
  return new IngestReceipt(request.requestId, '00000000-0000-4000-8000-000000000001', request.expectedRevision + 1, '00000000-0000-4000-8000-000000000002');
}

export function sendReceipt(response, receipt) {
  response.setHeader('Content-Type', UEBA_MEDIA_TYPE);
  response.end(encodeUeba(IngestReceipt.binCodec(), receipt));
}
