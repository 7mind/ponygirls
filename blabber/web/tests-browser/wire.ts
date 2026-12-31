/** Playwright intercepts the actual bytes, including when a case replaces just one response. */
import type { Request } from "playwright-core";
import { decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
export { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";

export function failure(code: string, message: string, reason: string | null = null): Buffer {
  return Buffer.from(encodeUeba(Failure.binCodec(), new Failure(code, message, reason ?? undefined)));
}

export function historyRequest(request: Request): HistoryRequest {
  return decodeUeba(HistoryRequest.binCodec(), request.postDataBuffer()!);
}

export function markRequest(request: Request): MarkReadRequest {
  return decodeUeba(MarkReadRequest.binCodec(), request.postDataBuffer()!);
}
