// Test-only projections for the browser drivers. Playwright's postData() and response.text() are lossy for UEBA.
import assert from 'node:assert/strict';
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../../web/dashboard/current/BaboonSharedRuntime.js';
import { ClientEnvelope, ContentEnvelope, ServerEnvelope } from '../../web/dashboard/current/manure/api/index.js';

export { UEBA_MEDIA_TYPE };
export const headers = { 'Content-Type': UEBA_MEDIA_TYPE, Accept: UEBA_MEDIA_TYPE };
const ctx = BaboonCodecContext.Default;
export const encode = (type, value) => Buffer.from(encodeUeba(type.binCodec(), type.jsonCodec().decode(ctx, value)));
export const decode = (type, bytes) => type.jsonCodec().encode(ctx, decodeUeba(type.binCodec(), bytes));
export const envelope = (path, bytes) => {
  if (path === '/api/current') return decode(ClientEnvelope, bytes);
  if (path.endsWith('/__manure/current')) return decode(ContentEnvelope, bytes);
  return null;
};
export function posted(request) {
  return request.method() === 'POST' ? envelope(new URL(request.url()).pathname, request.postDataBuffer()) : null;
}
export function serverReply(requestId, result, status = 200) {
  return new Response(encode(ServerEnvelope, { requestId, result }), { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE } });
}
export function unavailable(requestId) {
  return encode(ServerEnvelope, { requestId, result: { Error: { failure: { code: 'Unavailable', message: 'controlled fixture', retryAfterSeconds: 1 } } } });
}
export async function management(page, base, command, extraHeaders = {}) {
  const requestId = crypto.randomUUID();
  const data = encode(ClientEnvelope, { requestId, apiVersion: ClientEnvelope.BaboonDomainVersion, command });
  const response = await page.request.post(base + '/api/current', { headers: { ...headers, Origin: base, ...extraHeaders }, data });
  assert.equal(response.headers()['content-type'], UEBA_MEDIA_TYPE);
  const body = decode(ServerEnvelope, await response.body());
  assert.equal(body.requestId, requestId);
  return { status: response.status(), body };
}

// In-page fault injection operates on the same generated codecs the dashboard loads. Leave unrelated requests alone
// (including content pages, which do not serve the dashboard modules).
export function installWire(page) {
  return page.addInitScript(() => {
    window.__manureCurrent = async (url, options) => {
      if (new URL(String(url), location.href).pathname !== '/api/current' || options?.method !== 'POST') return {};
      const { ClientEnvelope, ServerEnvelope } = await import('/current/manure/api/index.js');
      const { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } = await import('/current/BaboonSharedRuntime.js');
      const ctx = BaboonCodecContext.Default;
      const { requestId, command } = ClientEnvelope.jsonCodec().encode(ctx, decodeUeba(ClientEnvelope.binCodec(), options.body));
      const read = async response => {
        if (response.headers.get('Content-Type') !== UEBA_MEDIA_TYPE) throw new Error('wrong reply media type');
        return ServerEnvelope.jsonCodec().encode(ctx, decodeUeba(ServerEnvelope.binCodec(), new Uint8Array(await response.arrayBuffer())));
      };
      const reply = (value, status) => new Response(encodeUeba(ServerEnvelope.binCodec(), ServerEnvelope.jsonCodec().decode(ctx, value)),
        { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE } });
      const unavailable = () => reply({ requestId, result: { Error: { failure: { code: 'Unavailable', message: 'controlled fixture', retryAfterSeconds: 1 } } } }, 503);
      return { command, read, reply, unavailable };
    };
  });
}
