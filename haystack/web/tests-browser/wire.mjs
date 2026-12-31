// Controlled HTTP/WebSocket fixtures and Playwright observations. Test values are local
// projections: only bytes accepted by the generated codecs cross the browser boundary.
import assert from "node:assert/strict";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import "../../scripts/register-generated.mjs";

// Standalone browser runners also use this module without a Node --import flag.
const api = await import("../../generated/typescript/haystack/api/index.ts");
const { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } = await import("../../generated/typescript/BaboonSharedRuntime.ts");
const shared = (root, name) => import(root === undefined ? new URL(`../../../shared/${name}-web/${name}-ueba.js`, import.meta.url)
  : pathToFileURL(join(root, `${name}-ueba.js`)));
const { decodeAccountRequest, decodeAccountResponse, encodeAccountResponse } = await shared(process.env.HAYSTACK_ACCOUNT_WEB_ROOT ?? process.env.ACCOUNT_WEB_ROOT, "account");
const { encodeModelsResponse } = await shared(process.env.MODELS_WEB_ROOT, "models");
export { UEBA_MEDIA_TYPE, decodeAccountResponse };

const domain = {
  "/api/v1/whoami": [null, api.Identity], "/api/v1/logout": [null, api.Ack],
  "/api/v1/get": [api.GetRequest, api.Item], "/api/v1/put": [api.PutRequest, api.PutResult],
  "/api/v1/search": [api.SearchRequest, api.SearchResult], "/api/v1/history": [api.HistoryRequest, api.HistoryResult],
  "/api/v1/find": [api.FindRequest, api.FindResult], "/api/v1/find-analyze": [api.QueryRequest, api.AnalyzeResult],
  "/api/v1/complete": [api.QueryRequest, api.CompletionResult], "/api/v1/values": [api.ValuesRequest, api.ValuesResult],
};
const ctx = BaboonCodecContext.Default;
const encode = (type, value) => Buffer.from(encodeUeba(type.binCodec(), type.jsonCodec().decode(ctx, value)));
const decode = (type, bytes) => type.jsonCodec().encode(ctx, decodeUeba(type.binCodec(), bytes));
export function requestValue(path, bytes) {
  if (path.startsWith("/api/account/")) return decodeAccountRequest("POST", path, bytes);
  const [type] = domain[path];
  if (type !== null) return decode(type, bytes);
  assert.equal(bytes?.length ?? 0, 0);
  return null;
}
export function postData(request) {
  return requestValue(new URL(request.url()).pathname, request.postDataBuffer());
}
export function responseBytes(method, path, status, value) {
  const account = path.startsWith("/api/account/");
  if (status >= 400) {
    const { code, message, spans = [], currentRevision = null } = value.error ?? value;
    value = account ? { error: { code, message } } : { code, message, spans, currentRevision };
  }
  if (account) return Buffer.from(encodeAccountResponse(method, path, status, value));
  if (path.startsWith("/api/models/")) return Buffer.from(encodeModelsResponse(path, status, value));
  return encode(status >= 400 ? api.Failure : domain[path][1], value);
}
export function reply(route, status, value) {
  const request = route.request();
  const body = responseBytes(request.method(), new URL(request.url()).pathname, status, value);
  return route.fulfill({ status, contentType: UEBA_MEDIA_TYPE, headers: { "Cache-Control": "no-store" }, body });
}
export const liveBytes = (frame) => encode(api.LiveFrame, frame);
export const liveValue = (bytes) => {
  assert.ok(Buffer.isBuffer(bytes), "expected a binary WebSocket message");
  return decode(api.LiveFrame, bytes);
};
