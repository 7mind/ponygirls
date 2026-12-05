// Haystack browser API client. All state travels in JSON bodies or the
// HttpOnly cookie (never URLs); saved UI state lives in the URL fragment,
// which browsers never send to the server.
export class AuthError extends Error {
  constructor() {
    super("not authenticated");
    this.name = "AuthError";
  }
}

class SupersededRequestError extends Error {
  constructor() {
    super("request belongs to a superseded session");
    this.name = "SupersededRequestError";
  }
}

export class NetworkError extends Error {
  constructor() {
    super("server unreachable");
    this.name = "NetworkError";
  }
}

export interface ApiFault {
  code: string;
  message: string;
  spans?: Array<{ message: string; start: number; end: number }>;
  currentRevision?: number;
}

export class ApiError extends Error {
  readonly code: string;
  readonly status: number;
  readonly spans: ApiFault["spans"];
  constructor(status: number, fault: ApiFault) {
    super(fault.message);
    this.name = "ApiError";
    this.code = fault.code;
    this.status = status;
    this.spans = fault.spans;
  }
}

/** A semantic/hybrid search the server refused with one of its fixed reasons (HTTP 503 `unavailable`). */
export class RetrievalUnavailable extends Error {
  readonly reason: string;
  constructor(reason: string) {
    super(reason);
    this.name = "RetrievalUnavailable";
    this.reason = reason;
  }
}

import { stringify } from "lossless-json";
import { MODES, UNAVAILABLE_REASONS, type RetrievalModeName } from "./retrieve-state.ts";
import { WriteCoordinator } from "./pending-write.ts";
export { PendingWriteBlocked } from "./pending-write.ts";
import { parseRaw as parse } from "./lossless-json.ts";
import { BaboonCodecContext } from "../../generated/typescript/BaboonSharedRuntime.ts";
import {
  Ack, AnalyzeResult, CompletionResult, DocumentPayload, Failure, FindRequest, FindResult, GetRequest,
  HistoryRequest, HistoryResult, Identity, Item as WireItem,
  PutRequest, PutResult, QueryRequest, RetrievalCapabilities, RetrievalMode, RetrievalMode_parse, RetrieveRequest, RetrieveResult,
  SearchRequest, SearchResult, SearchSort as WireSearchSort, Summary as WireSummary, ValuesRequest, ValuesResult,
  type FindEvidence, type FindRecord,
} from "../../generated/typescript/haystack/api/index.ts";

const context = BaboonCodecContext.Default;
const version = WireItem.BaboonDomainVersion;
interface Codec<T> {
  encode(context: BaboonCodecContext, value: T): unknown;
  decode(context: BaboonCodecContext, json: unknown): T;
}
/** `serviceUnavailable`: a 503 is decoded like other failures (retrieval reasons) instead of being a network error. */
async function request(path: string, init: RequestInit, serviceUnavailable = false): Promise<Response> {
  let res: Response;
  try { res = await fetch(path, init); } catch { throw new NetworkError(); }
  if (res.status === 502 || (res.status === 503 && !serviceUnavailable) || res.status === 504) throw new NetworkError();
  return res;
}
async function call<T>(path: string, codec: Codec<T>, body?: unknown, method = "POST", signal?: AbortSignal): Promise<T> {
  const owner = sessionIdentity;
  return callCurrent(path, codec, body, method, () => sessionIdentity === owner, signal);
}
async function callCurrent<T>(path: string, codec: Codec<T>, body: unknown, method: string, isCurrent: () => boolean, signal?: AbortSignal,
  serviceUnavailable = false): Promise<T> {
  const res = await request(path, {
    method, headers: { "Content-Type": "application/json", "X-Haystack-Version": version },
    body: method === "GET" ? undefined : JSON.stringify(body ?? {}), signal,
  }, serviceUnavailable);
  if (!isCurrent()) throw new SupersededRequestError();
  if (res.status === 401) {
    writes.clear(); sessionIdentity = { key: undefined };
    throw new AuthError();
  }
  let parsed: unknown;
  try { parsed = await res.json(); }
  catch {
    if (!isCurrent()) throw new SupersededRequestError();
    throw new ApiError(res.status, { code: "unavailable", message: "bad response" });
  }
  if (!isCurrent()) throw new SupersededRequestError();
  if (!res.ok) {
    try {
      const fault = Failure.jsonCodec().decode(context, parsed);
      if (typeof fault.code !== "string" || typeof fault.message !== "string" || !Array.isArray(fault.spans)) throw new Error("failure");
      throw new ApiError(res.status, fault);
    } catch (error) {
      if (error instanceof ApiError) throw error;
      throw new ApiError(res.status, { code: "unavailable", message: "bad response" });
    }
  }
  try { return codec.decode(context, parsed); }
  catch { throw new ApiError(res.status, { code: "unavailable", message: "bad response" }); }
}
function encode<T>(codec: Codec<T>, value: T): unknown { return codec.encode(context, value); }

export interface Principal {
  userId: string;
  type: "human" | "agent";
  tokenId: string;
  activityProjectId: string;
}

export type SearchSortField = "key" | "title" | "project" | "type" | "status" | "importance" | "human-attention" | "modified-at" | "revision";
export interface SearchSort {
  readonly field: SearchSortField;
  readonly direction: "asc" | "desc";
}

export interface ItemMetadata {
  createdAt: string;
  createdBy: string;
  modifiedAt: string;
  modifiedBy: string;
}

export interface Item {
  key: string;
  revision: number;
  document: DocumentBody;
  metadata: ItemMetadata;
}

export interface DocumentBody {
  title: string;
  description: string;
  // fields stays raw text client-side so big integers never round.
  fieldsJson: string;
  type: string;
  status: string;
  importance: string;
  humanAttention: "required" | "cleared";
  links: Array<[string, string]>;
  tags: string[];
}

export interface Summary {
  project: string;
  item: string;
  revision: number;
  title: string;
  type: string;
  status: string;
  importance: string;
  humanAttention: string;
  tags?: string[];
  modifiedAt: string;
  modifiedBy: string;
}

export function summaryKey(summary: Pick<Summary, "project" | "item">): string {
  const encode = (value: string) => encodeURIComponent(value).replace(/[!'()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`);
  return `${encode(summary.project)}:${encode(summary.item)}`;
}

const toSummary = (item: WireSummary): Summary => ({ project: item.project, item: item.item, revision: item.revision,
  title: item.title, type: item.docType, status: item.status, importance: item.importance, humanAttention: item.humanAttention,
  tags: item.tags, modifiedAt: item.modifiedAt, modifiedBy: item.modifiedBy });

/** One request of the unified search (`POST /api/v1/find`); `cursor` undefined asks for the first page. Evidence is always asked for. */
export interface FindQuery {
  readonly query: string;
  readonly limit: number;
  readonly cursor: string | undefined;
  readonly sort: SearchSort;
  readonly preferRelevance: boolean;
}

/**
 * One reason a record was found: by its `Words` (in its current revision) or by its `Meaning` (in the `revision` that is
 * indexed), where, and the excerpt. `marks` are ascending, non-empty, half-open UTF-16 ranges of `excerpt`.
 */
export interface Evidence {
  kind: "Words" | "Meaning";
  field: string;
  pointer: string;
  revision: number;
  excerpt: string;
  cutBefore: boolean;
  cutAfter: boolean;
  marks: Array<{ start: number; end: number }>;
}

/** A found record. `score`: the exact decimal text, in a relevance-ordered answer only. */
export interface FoundRecord {
  summary: Summary;
  score: string | undefined;
  description: { text: string; cut: boolean } | undefined;
  evidence: Evidence[];
}

/**
 * What an answer of the unified search says of itself. `mode`: absent for a query without search text. `defaulted`: the
 * query names no mode. `fallbackReason`: the server's fixed message of a defaulted lexical answer. `total`: the records
 * the query selects, present exactly in a relevance-ordered answer. `nearestPerText`: present when the mode is
 * semantic or hybrid.
 */
export interface FindAnswer {
  mode: RetrievalModeName | undefined;
  defaulted: boolean;
  fallbackReason: string | undefined;
  relevanceOrdered: boolean;
  total: number | undefined;
  nearestPerText: number | undefined;
  pending: number;
}

export interface FoundPage extends FindAnswer {
  records: FoundRecord[];
  cursor: string | undefined;
}

/** One ranked hit: the record's best evidence chunk. */
export interface RetrievedHit {
  key: string;
  revision: number;
  field: string;
  pointer: string;
  text: string;
  score: number;
}

/** One page of ranked search; counts as the server declares them (`countScope` ExactMatches or CandidateWindow). */
export interface RetrievedPage {
  hits: RetrievedHit[];
  mode: RetrievalModeName;
  countScope: string;
  total: number;
  rankingLimit: number | undefined;
  pending: number;
}

const modeName = (mode: RetrievalMode): RetrievalModeName => {
  const name = MODES.find((candidate) => candidate === mode);
  if (name === undefined) throw new ApiError(200, { code: "unavailable", message: "bad response" });
  return name;
};
/** Counts are i64 on the wire; the dashboard shows and pages them as safe integers. */
const count = (value: bigint): number => {
  if (value < 0n || value > BigInt(Number.MAX_SAFE_INTEGER)) throw new ApiError(200, { code: "unavailable", message: "bad response" });
  return Number(value);
};

function toEvidence(entry: FindEvidence): Evidence {
  let end = 0;
  for (const mark of entry.marks) {
    if (!Number.isInteger(mark.start) || !Number.isInteger(mark.end) || mark.start < end || mark.end <= mark.start || mark.end > entry.excerpt.length)
      throw new ApiError(200, { code: "unavailable", message: "bad response" });
    end = mark.end;
  }
  return { kind: entry.kind, field: entry.field, pointer: entry.pointer, revision: entry.revision, excerpt: entry.excerpt,
    cutBefore: entry.cutBefore, cutAfter: entry.cutAfter, marks: entry.marks.map((mark) => ({ start: mark.start, end: mark.end })) };
}
const toFound = (record: FindRecord): FoundRecord => ({
  summary: toSummary(record.summary), score: record.score,
  description: record.description === undefined ? undefined : { text: record.description.text, cut: record.description.cut },
  evidence: record.evidence.map(toEvidence),
});

export interface RevisionMeta {
  revision: number;
  modifiedAt: string;
  modifiedBy: string;
  tokenId: string;
}

/** Parse a served item with the shared exact JSON codec: it arrives as lossless
 *  canonical text and big integers must survive the browser too. fieldsJson
 *  stays canonical text end to end (displayed and re-sent verbatim). */
function toItem(raw: WireItem): Item {
  let doc: Record<string, unknown>;
  try {
    doc = parse(raw.document.json) as Record<string, unknown>;
    if (typeof raw.key !== "string" || !Number.isSafeInteger(raw.revision) || raw.revision < 1 ||
        typeof doc !== "object" || doc === null || Array.isArray(doc)) throw new Error("item");
  } catch { throw new ApiError(200, { code: "unavailable", message: "bad response" }); }
  return {
    key: raw.key, revision: raw.revision,
    document: {
      title: String(doc["title"] ?? ""), description: String(doc["description"] ?? ""),
      fieldsJson: stringify(doc["fields"] ?? {}) ?? "{}", type: String(doc["type"] ?? ""),
      status: String(doc["status"] ?? ""), importance: String(doc["importance"] ?? ""),
      humanAttention: doc["human-attention"] === "required" ? "required" : "cleared",
      links: Array.isArray(doc["links"]) ? doc["links"] as Array<[string, string]> : [],
      tags: Array.isArray(doc["tags"]) ? doc["tags"].filter((t): t is string => typeof t === "string") : [],
    }, metadata: raw.metadata,
  };
}

/** Assemble a put body with the fields textarea spliced in RAW (validated
 *  losslessly first) so edited big integers never round-trip through
 *  JSON.parse/stringify. Throws Error("fields") on invalid JSON. */
export function buildDocumentJson(parts: {
  title: string;
  description: string;
  fieldsRaw: string;
  type: string;
  status: string;
  importance: string;
  attention: string;
  links: Array<[string, string]>;
  tags?: string[];
}): string {
  try {
    parse(parts.fieldsRaw);
  } catch {
    throw new Error("fields");
  }
  return (
    `{"title":${JSON.stringify(parts.title)},` +
    `"description":${JSON.stringify(parts.description)},` +
    `"fields":${parts.fieldsRaw},` +
    `"type":${JSON.stringify(parts.type)},` +
    `"status":${JSON.stringify(parts.status)},` +
    `"importance":${JSON.stringify(parts.importance)},` +
    `"human-attention":${JSON.stringify(parts.attention)},` +
    `"links":${JSON.stringify(parts.links)},` +
    `"tags":${JSON.stringify(parts.tags ?? [])}}`
  );
}

/** Parse a comma-separated tags input into a clean string array. */
export function parseTagsInput(text: string): string[] {
  return text
    .split(",")
    .map((t) => t.trim())
    .filter((t) => t.length > 0);
}

/** Client-generated UUIDv7 request ids (time-ordered, random). */
export function uuidv7(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  const timestampBytes = 6;
  let timestamp = BigInt(Date.now());
  for (let i = timestampBytes - 1; i >= 0; i--) {
    bytes[i] = Number(timestamp & 0xffn);
    timestamp >>= 8n;
  }
  bytes[6] = (bytes[6]! & 0x0f) | 0x70;
  bytes[8] = (bytes[8]! & 0x3f) | 0x80;
  const hex = [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

interface SessionIdentity { readonly key: string | undefined }
let sessionIdentity: SessionIdentity = { key: undefined };
const identityKey = (identity: Identity): string => JSON.stringify([identity.userId, identity.tokenId]);
const writes = new WriteCoordinator<PutResult>(
  async (op) => {
    const result = await call("/api/v1/put", PutResult.jsonCodec(), encode(PutRequest.jsonCodec(),
      new PutRequest(op.key, new DocumentPayload(op.documentJson), op.expectedRevision, op.requestId)));
    if (result.key !== op.key || !Number.isSafeInteger(result.revision) || result.revision < 1 || typeof result.replayed !== "boolean" ||
        typeof result.metadata.modifiedAt !== "string" || typeof result.metadata.modifiedBy !== "string")
      throw new ApiError(200, { code: "unavailable", message: "bad response" });
    return result;
  },
  // A decoded terminal client fault establishes an outcome; transport failures,
  // unreadable 2xx responses, request timeout and server failures do not.
  (error) => error instanceof AuthError || (error instanceof ApiError && error.status >= 400 && error.status < 500 && error.status !== 408),
);
export const api = {
  pendingWrite: writes.snapshot,
  clearSessionWrites: () => { writes.clear(); sessionIdentity = { key: undefined }; },
  subscribePendingWrite: writes.subscribe,
  subscribeConfirmedWrite: writes.subscribeConfirmed,
  retryPendingWrite: () => writes.retry(),
  logout: async () => { const result = await call("/api/v1/logout", Ack.jsonCodec()); writes.clear(); sessionIdentity = { key: undefined }; return result; },
  whoami: async (isCurrent: () => boolean): Promise<Principal> => {
    const identity = await callCurrent("/api/v1/whoami", Identity.jsonCodec(), undefined, "GET", isCurrent);
    if (isCurrent()) {
      const key = identityKey(identity);
      if (sessionIdentity.key !== undefined && sessionIdentity.key !== key) writes.clear();
      if (sessionIdentity.key !== key) sessionIdentity = { key };
    }
    return { userId: identity.userId, type: identity.userType as Principal["type"], tokenId: identity.tokenId, activityProjectId: identity.activityProjectId };
  },
  /** `signal` aborts the request: its caller has stopped waiting for it. */
  get: async (key: string, revision?: number, signal?: AbortSignal) => toItem(await call("/api/v1/get", WireItem.jsonCodec(),
    encode(GetRequest.jsonCodec(), new GetRequest(key, revision)), "POST", signal)),
  put: (key: string, documentJson: string, expectedRevision: number, requestId: string) =>
    writes.execute({ key, documentJson, expectedRevision, requestId }),
  search: async (query: string, opts?: { project?: string; limit?: number; cursor?: string; sort?: SearchSort }) => {
    const sort = opts?.sort ?? { field: "key", direction: "asc" };
    const result = await call("/api/v1/search", SearchResult.jsonCodec(), encode(SearchRequest.jsonCodec(),
      new SearchRequest(query, opts?.project, opts?.limit ?? 20, opts?.cursor, new WireSearchSort(sort.field, sort.direction))));
    return { items: result.items.map(toSummary), cursor: result.cursor };
  },
  /**
   * One page of the unified search. A refusal of the query's or the cursor's mode with one of the server's two fixed
   * reasons is a RetrievalUnavailable, every other 503 a network error.
   */
  find: async (request: FindQuery): Promise<FoundPage> => {
    const owner = sessionIdentity;
    let result: FindResult;
    try {
      result = await callCurrent("/api/v1/find", FindResult.jsonCodec(), encode(FindRequest.jsonCodec(),
        new FindRequest(request.query, request.limit, request.cursor, new WireSearchSort(request.sort.field, request.sort.direction), request.preferRelevance, true)),
        "POST", () => sessionIdentity === owner, undefined, true);
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 503) throw error;
      if (error.code === "unavailable" && UNAVAILABLE_REASONS.includes(error.message)) throw new RetrievalUnavailable(error.message);
      throw new NetworkError();
    }
    if (result.relevanceOrdered !== (result.total !== undefined)) throw new ApiError(200, { code: "unavailable", message: "bad response" });
    return {
      records: result.records.map(toFound), cursor: result.cursor, mode: result.mode === undefined ? undefined : modeName(result.mode),
      defaulted: result.defaulted, fallbackReason: result.fallbackReason, relevanceOrdered: result.relevanceOrdered,
      total: result.total === undefined ? undefined : count(result.total), nearestPerText: result.nearestPerText, pending: count(result.pending),
    };
  },
  /** Diagnostics of the unified language for `query`; the bounds that depend on the answering mode come from `find`. */
  findAnalyze: async (query: string) => {
    const result = await call("/api/v1/find-analyze", AnalyzeResult.jsonCodec(), encode(QueryRequest.jsonCodec(), new QueryRequest(query, query.length)));
    return { valid: result.valid, diagnostics: result.spans };
  },
  history: (key: string) => call("/api/v1/history", HistoryResult.jsonCodec(), encode(HistoryRequest.jsonCodec(), new HistoryRequest(key))),
  historyGet: async (key: string, revision: number) => toItem(await call("/api/v1/get", WireItem.jsonCodec(),
    encode(GetRequest.jsonCodec(), new GetRequest(key, revision)))),
  analyze: async (query: string) => {
    const result = await call("/api/v1/query/analyze", AnalyzeResult.jsonCodec(), encode(QueryRequest.jsonCodec(), new QueryRequest(query, query.length)));
    return { valid: result.valid, diagnostics: result.spans };
  },
  complete: (query: string, caret = query.length) => call("/api/v1/complete", CompletionResult.jsonCodec(),
    encode(QueryRequest.jsonCodec(), new QueryRequest(query, caret))),
  values: (field: string) => call("/api/v1/values", ValuesResult.jsonCodec(), encode(ValuesRequest.jsonCodec(), new ValuesRequest(field))),
  /** The retrieval modes this server serves: Lexical always, Semantic and Hybrid only with a configured embedding. */
  capabilities: async (): Promise<RetrievalModeName[]> =>
    (await call("/api/v1/capabilities", RetrievalCapabilities.jsonCodec(), undefined, "GET")).modes.map(modeName),
  /** Serves exactly `mode`; a refusal with a fixed reason is a RetrievalUnavailable, every other 503 a network error. */
  retrieve: async (query: string, mode: RetrievalModeName, opts: { project: string | undefined; includeArchived: boolean; offset: number; limit: number }): Promise<RetrievedPage> => {
    const owner = sessionIdentity;
    let result: RetrieveResult;
    try {
      result = await callCurrent("/api/v1/retrieve", RetrieveResult.jsonCodec(), encode(RetrieveRequest.jsonCodec(),
        new RetrieveRequest(query, RetrievalMode_parse(mode), opts.project, opts.includeArchived, opts.offset, opts.limit)), "POST", () => sessionIdentity === owner, undefined, true);
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 503) throw error;
      if (error.code === "unavailable" && UNAVAILABLE_REASONS.includes(error.message)) throw new RetrievalUnavailable(error.message);
      throw new NetworkError();
    }
    return {
      hits: result.sources.map((source) => ({ key: source.key, revision: source.revision, field: source.field, pointer: source.pointer, text: source.text, score: source.score })),
      mode: modeName(result.mode), countScope: result.countScope, total: count(result.total), rankingLimit: result.rankingLimit, pending: count(result.pending),
    };
  },
};
