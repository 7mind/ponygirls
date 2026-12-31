/** The same transport bounds as the server (`Http`), distinct from its UTF-8 limits on the fields themselves. */
import { decodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { BlabberFailure, FAILURE_CODE } from "../client.ts";
import type { ServiceLimits } from "../limits.ts";
import { OPERATIONS, type Operation, type RequestOf } from "../operations.ts";

const ENVELOPE_BYTES = 8192;
const BYTE_ALLOWANCE = 6;
const RECIPIENT_BYTES = 68;
const SEARCH_UNITS = 2048 + 63 + 32 + 8;

export function maxRequestBytes(operation: Operation, limits: ServiceLimits): number {
  return ENVELOPE_BYTES + (operation === "search" ? SEARCH_UNITS * BYTE_ALLOWANCE
    : limits.bodyBytes * BYTE_ALLOWANCE + limits.recipients * RECIPIENT_BYTES);
}

/** A compact request DTO, including all optional field tags and no trailing data. Called after admission. */
export function decodeRequest<K extends Operation>(operation: K, body: Buffer | null): RequestOf<K> {
  const codec = OPERATIONS[operation].request;
  if (codec === null) return undefined as RequestOf<K>;
  if (body === null) throw new BlabberFailure(FAILURE_CODE.tooLarge, "request too large", null, null, null);
  try {
    return decodeUeba(codec, body);
  } catch {
    throw new BlabberFailure(FAILURE_CODE.invalid, "invalid UEBA request", null, null, null);
  }
}
