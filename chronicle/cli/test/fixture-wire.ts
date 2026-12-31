// The synthetic server projects its existing cases to and from the actual route DTOs.
// Only the MCP endpoint uses JSON on the wire.
import assert from 'node:assert/strict';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { decodeAccountRequest, encodeAccountResponse } from '../src/account-ueba.js';
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../../generated/typescript/BaboonSharedRuntime.js';
import { ArchiveHelpOffer } from '../../generated/typescript/chronicle/api/ArchiveHelpOffer.js';
import { ClientEnvelope } from '../../generated/typescript/chronicle/api/ClientEnvelope.js';
import { CollectorProgressUpdate } from '../../generated/typescript/chronicle/api/CollectorProgressUpdate.js';
import { CollectorProgressAck } from '../../generated/typescript/chronicle/api/CollectorProgressAck.js';
import { Failure } from '../../generated/typescript/chronicle/api/Failure.js';
import { IngestRequest } from '../../generated/typescript/chronicle/api/IngestRequest.js';
import { IngestReceipt } from '../../generated/typescript/chronicle/api/IngestReceipt.js';
import { Operation_Hello } from '../../generated/typescript/chronicle/api/Operation.js';
import { RawManifest } from '../../generated/typescript/chronicle/api/RawManifest.js';
import { ServerEnvelope } from '../../generated/typescript/chronicle/api/ServerEnvelope.js';
import { VersionInfo } from '../../generated/typescript/chronicle/api/VersionInfo.js';

const ctx = BaboonCodecContext.Default;
export function clientMessage(bytes: Uint8Array, first: boolean): unknown {
  const request = first ? decodeUeba(ArchiveHelpOffer.binCodec(), bytes) : decodeUeba(ClientEnvelope.binCodec(), bytes);
  assert.equal(request.operation instanceof Operation_Hello, first);
  if (request instanceof ArchiveHelpOffer) assert.equal(request.wantArchiveReader, false);
  return ClientEnvelope.jsonCodec().encode(ctx, new ClientEnvelope(request.requestId, request.operation));
}
export function serverMessage(value: unknown): Uint8Array {
  return encodeUeba(ServerEnvelope.binCodec(), ServerEnvelope.jsonCodec().decode(ctx, value));
}
export async function requestBody(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk);
  const data = Buffer.concat(chunks), path = request.url!;
  if (path === '/mcp') {
    assert.equal(request.headers.accept, 'application/json, text/event-stream');
    assert.equal(request.headers['content-type'], 'application/json');
    return data.toString('utf8');
  }
  assert.equal(request.headers.accept, request.headers.range === undefined ? UEBA_MEDIA_TYPE : 'application/octet-stream');
  if (request.method === 'GET') {
    assert.equal(request.headers['content-type'], undefined); assert.equal(data.byteLength, 0); return '';
  }
  assert.equal(request.headers['content-type'], UEBA_MEDIA_TYPE);
  assert.equal(request.headers['content-length'], String(data.byteLength));
  if (path.startsWith('/api/account/')) return JSON.stringify(decodeAccountRequest(request.method!, path, data));
  if (path === '/api/jobs/v1') return JSON.stringify(ClientEnvelope.jsonCodec().encode(ctx, decodeUeba(ClientEnvelope.binCodec(), data)));
  if (path === '/api/ingest') return JSON.stringify(IngestRequest.jsonCodec().encode(ctx, decodeUeba(IngestRequest.binCodec(), data)));
  if (path === '/api/collector/progress') return JSON.stringify(CollectorProgressUpdate.jsonCodec().encode(ctx, decodeUeba(CollectorProgressUpdate.binCodec(), data)));
  throw new Error(`Unknown fixture path: ${path}`);
}
export function binaryReply(response: ServerResponse, status: number, bytes: Uint8Array, headers: Record<string, string | string[]> = {}): void {
  response.writeHead(status, { 'Content-Type': UEBA_MEDIA_TYPE, ...headers }); response.end(bytes);
}
export function reply(response: ServerResponse, status: number, value: unknown, headers: Record<string, string | string[]>): void {
  const { url: path, method } = response.req;
  if (path === '/mcp') { response.writeHead(status, { 'Content-Type': 'application/json', ...headers }); response.end(JSON.stringify(value)); return; }
  if (status === 404 && value !== null && typeof value === 'object' && !Object.keys(value).length) { response.writeHead(status, headers); response.end(); return; }
  let bytes: Uint8Array;
  if (path!.startsWith('/api/account/')) bytes = encodeAccountResponse(method!, path!, status, value);
  else if (status >= 400) bytes = encodeUeba(Failure.binCodec(), Failure.jsonCodec().decode(ctx, value));
  else if (path === '/api/versions') bytes = encodeUeba(VersionInfo.binCodec(), VersionInfo.jsonCodec().decode(ctx, value));
  else if (path === '/api/jobs/v1') bytes = serverMessage(value);
  else if (path === '/api/ingest') bytes = encodeUeba(IngestReceipt.binCodec(), IngestReceipt.jsonCodec().decode(ctx, value));
  else if (path === '/api/collector/progress') bytes = encodeUeba(CollectorProgressAck.binCodec(), CollectorProgressAck.jsonCodec().decode(ctx, value));
  else if (path!.startsWith('/api/raw/')) bytes = encodeUeba(RawManifest.binCodec(), RawManifest.jsonCodec().decode(ctx, value));
  else throw new Error(`Unknown fixture path: ${path}`);
  binaryReply(response, status, bytes, headers);
}
