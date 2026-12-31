// Behavioral-Active-Blackbox-Atomic; regression: UUIDv7 must carry Unix time.
import { test } from "node:test";
import assert from "node:assert/strict";
import { buildDocumentJson, parseTagsInput, uuidv7 } from "../src/api.ts";

test("UUIDv7 carries its creation timestamp, version, and variant", () => {
  const before = Date.now();
  const id = uuidv7();
  const after = Date.now();
  const timestamp = Number.parseInt(id.replaceAll("-", "").slice(0, 12), 16);
  assert.ok(timestamp >= before && timestamp <= after, `timestamp ${timestamp} is outside ${before}..${after}`);
  assert.equal(id[14], "7");
  assert.match(id[19]!, /[89ab]/);
});

test("parseTagsInput splits on commas and trims", () => {
  assert.deepEqual(parseTagsInput(""), []);
  assert.deepEqual(parseTagsInput("mcp, urgent "), ["mcp", "urgent"]);
  assert.deepEqual(parseTagsInput("a,, b , ,c"), ["a", "b", "c"]);
  assert.deepEqual(parseTagsInput("Machine Learning, mcp"), ["Machine Learning", "mcp"]);
});

test("buildDocumentJson carries tags verbatim", () => {
  const json = buildDocumentJson({
    title: "t",
    description: "d",
    fieldsRaw: '{"n":9007199254740993}',
    type: "fact",
    status: "actual",
    importance: "low",
    attention: "cleared",
    links: [],
    tags: ["mcp", "Machine Learning"],
  });
  assert.ok(json.includes('"tags":["mcp","Machine Learning"]'));
  assert.ok(json.includes("9007199254740993"));
  const omitted = buildDocumentJson({
    title: "t",
    description: "d",
    fieldsRaw: "{}",
    type: "fact",
    status: "actual",
    importance: "low",
    attention: "cleared",
    links: [],
  });
  assert.ok(omitted.includes('"tags":[]'));
});

// BG, specified: exercise the owned client against the actual generated current
// codecs, not duplicate structural DTOs or historical hand-written envelopes.
import { api, ApiError, AuthError, NetworkError } from "../src/api.ts";
import { type BaboonBinCodec, type BaboonJsonCodec, BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "../../generated/typescript/BaboonSharedRuntime.ts";
import {
  Ack, AnalyzeResult, CompletionResult, DocumentPayload, Failure, HistoryResult, Identity,
  Item, Metadata, PutResult, RevisionInfo, SearchResult, Span, Summary,
  ValuesResult, FindRequest, GetRequest, HistoryRequest, PutRequest, QueryRequest, SearchRequest, ValuesRequest,
} from "../../generated/typescript/haystack/api/index.ts";
const context = BaboonCodecContext.Default;
const currentRequest = () => true;
const metadata = new Metadata("2026-10-07T18:00:00Z", "agent", "2026-10-07T18:01:00Z", "op");
const identity = new Identity("op", "human", "browser", "agent-activity");
const documentJson = '{"title":"t","description":"d","fields":{"n":9007199254740993,"decimal":0.12345678901234567890123456789},"type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["mcp"]}';
function binary(bytes: Uint8Array<ArrayBuffer>, status = 200): Response {
  return new Response(bytes, { status, headers: { "Content-Type": UEBA_MEDIA_TYPE } });
}
function response<T>(codec: BaboonBinCodec<T>, value: T, status = 200): Response {
  return binary(encodeUeba(codec, value), status);
}
function unauthorized(): Response {
  return response(Failure.binCodec(), new Failure("unauthorized", "unauthorized", [], undefined), 401);
}
function requestBody(path: string, init: RequestInit): unknown {
  const types: Record<string, { binCodec(): BaboonBinCodec<unknown>; jsonCodec(): BaboonJsonCodec<unknown> }> = {
    "/api/v1/get": GetRequest, "/api/v1/put": PutRequest, "/api/v1/search": SearchRequest, "/api/v1/find": FindRequest,
    "/api/v1/history": HistoryRequest, "/api/v1/values": ValuesRequest, "/api/v1/complete": QueryRequest, "/api/v1/find-analyze": QueryRequest,
  };
  const type = types[path]!;
  assert.equal(new Headers(init.headers).get("Accept"), UEBA_MEDIA_TYPE);
  assert.equal(new Headers(init.headers).get("Content-Type"), UEBA_MEDIA_TYPE);
  assert.ok(init.body instanceof Uint8Array);
  return type.jsonCodec().encode(context, decodeUeba(type.binCodec(), init.body));
}

test("logout/whoami consume generated current acknowledgement and identity shapes", async (t) => {
  const requests: Array<{ path: string; init: RequestInit }> = [];
  const replies = [response(Identity.binCodec(), identity), response(Ack.binCodec(), new Ack(true))];
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => { requests.push({ path, init }); return replies.shift()!; });
  assert.deepEqual(await api.whoami(currentRequest), { userId: "op", type: "human", tokenId: "browser", activityProjectId: "agent-activity" });
  assert.equal((await api.logout()).ok, true);
  assert.deepEqual(requests.map(r => r.path), ["/api/v1/whoami", "/api/v1/logout"]);
  for (const r of requests) {
    const headers = new Headers(r.init.headers);
    assert.equal(headers.get("X-Haystack-Version"), Identity.BaboonDomainVersion);
    assert.equal(headers.get("Accept"), UEBA_MEDIA_TYPE);
    assert.equal(headers.has("Content-Type"), false);
    assert.equal(r.init.body, undefined);
  }
  assert.equal(requests[0]!.init.method, "GET");
});

test("get and historical get decode nested DocumentPayload without rounding or old route", async (t) => {
  const requests: Array<{ path: string; body: unknown }> = [];
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    requests.push({ path, body: requestBody(path, init) });
    return response(Item.binCodec(), new Item("p:i", 7, new DocumentPayload(documentJson), metadata));
  });
  for (const item of [await api.get("p:i"), await api.historyGet("p:i", 3)]) {
    assert.equal(item.key, "p:i"); assert.equal(item.revision, 7);
    assert.match(item.document.fieldsJson, /9007199254740993/);
    assert.match(item.document.fieldsJson, /0\.12345678901234567890123456789/);
    assert.deepEqual(item.document.tags, ["mcp"]); assert.equal(item.metadata.modifiedBy, "op");
  }
  assert.deepEqual(requests, [{ path: "/api/v1/get", body: { key: "p:i", revision: null } }, { path: "/api/v1/get", body: { key: "p:i", revision: 3 } }]);
});

test("put encodes DocumentPayload and current camelCase CAS/replay fields", async (t) => {
  const requestId = "0193e8d5-6f5c-7a1b-8c2d-000000000001";
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    assert.equal(path, "/api/v1/put");
    assert.deepEqual(requestBody(path, init), { key: "p:i", document: { json: documentJson }, expectedRevision: 7, requestId });
    return response(PutResult.binCodec(), new PutResult("p:i", 8, metadata, true));
  });
  const result = await api.put("p:i", documentJson, 7, requestId);
  assert.equal(result.revision, 8); assert.equal(result.replayed, true); assert.equal(result.metadata.modifiedBy, "op");
});

test("search uses generated defaults/explicit sort and projects docType for UI only", async (t) => {
  const requests: unknown[] = [];
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    assert.equal(path, "/api/v1/search"); requests.push(requestBody(path, init));
    return response(SearchResult.binCodec(), new SearchResult([
      new Summary("p:i", "p", "i", 2, "Title", "todo", "actual", "high", "required", ["mcp"], metadata.modifiedAt, "op"),
    ], "opaque"));
  });
  const first = await api.search("hello");
  assert.equal(first.items[0]!.type, "todo"); assert.equal(first.cursor, "opaque");
  await api.search("q", { project: "p", limit: 5, cursor: "opaque", sort: { field: "modified-at", direction: "desc" } });
  assert.deepEqual(requests, [
    { query: "hello", project: null, limit: 20, cursor: null, sort: { field: "key", direction: "asc" } },
    { query: "q", project: "p", limit: 5, cursor: "opaque", sort: { field: "modified-at", direction: "desc" } },
  ]);
});

test("history/completion/values use sole current generated bodies and results", async (t) => {
  const requests: Array<{ path: string; method: string; body: unknown }> = [];
  const replies = [response(HistoryResult.binCodec(), new HistoryResult([new RevisionInfo(2, metadata.modifiedAt, "op", "browser")])),
    response(CompletionResult.binCodec(), new CompletionResult(["type:"])), response(ValuesResult.binCodec(), new ValuesResult(["fact"]))];
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    requests.push({ path, method: init.method!, body: requestBody(path, init) }); return replies.shift()!;
  });
  assert.equal((await api.history("p:i")).revisions[0]!.revision, 2);
  assert.deepEqual((await api.complete("typ", 2)).suggestions, ["type:"]);
  assert.deepEqual((await api.values("type")).values, ["fact"]);
  assert.deepEqual(requests, [
    { path: "/api/v1/history", method: "POST", body: { key: "p:i" } },
    { path: "/api/v1/complete", method: "POST", body: { query: "typ", caret: 2 } },
    { path: "/api/v1/values", method: "POST", body: { field: "type" } },
  ]);
});

test("current direct Failure preserves diagnostics/status; outages and auth remain distinct", async (t) => {
  t.mock.method(globalThis, "fetch", async () => response(Failure.binCodec(), new Failure("invalid-query", "bad query", [new Span("bad", 1, 4)], undefined), 400));
  await assert.rejects(api.search("bad"), (e: unknown) => e instanceof ApiError && e.code === "invalid-query" && e.status === 400 && e.spans?.[0]?.start === 1);
  for (const status of [502, 503, 504]) {
    t.mock.method(globalThis, "fetch", async () => new Response("gateway", { status }));
    await assert.rejects(api.whoami(currentRequest), NetworkError);
  }
  t.mock.method(globalThis, "fetch", async () => unauthorized());
  await assert.rejects(api.whoami(currentRequest), AuthError);
  t.mock.method(globalThis, "fetch", async () => { throw new TypeError("offline"); });
  await assert.rejects(api.whoami(currentRequest), NetworkError);
});

test("malformed current item payload cannot fall back to an old document envelope", async (t) => {
  t.mock.method(globalThis, "fetch", async () => Response.json({ key: "p:i", revision: 1, document: JSON.parse(documentJson), metadata: {} }));
  await assert.rejects(api.get("p:i"), ApiError);
});

test("valid legacy JSON and malformed or mislabeled binary responses cannot establish an outcome", async (t) => {
  const item = new Item("p:i", 7, new DocumentPayload(documentJson), metadata);
  const bytes = encodeUeba(Item.binCodec(), item);
  for (const reply of [Response.json(Item.jsonCodec().encode(context, item)), new Response(bytes), binary(bytes.slice(0, -1)), binary(Uint8Array.of(...bytes, 0))]) {
    t.mock.method(globalThis, "fetch", async () => reply);
    await assert.rejects(api.get("p:i"), ApiError);
  }
  const id = uuidv7();
  t.mock.method(globalThis, "fetch", async () => Response.json({ code: "unauthorized", message: "proxy", spans: [] }, { status: 401 }));
  await assert.rejects(api.put("p:i", documentJson, 7, id), ApiError);
  assert.equal(api.pendingWrite()?.requestId, id);
  api.clearSessionWrites();
});

test("local encoding failure neither wraps the CAS revision nor strands the write lane", async (t) => {
  let calls = 0;
  t.mock.method(globalThis, "fetch", async () => {
    calls++;
    return response(PutResult.binCodec(), new PutResult("p:i", 8, metadata, false));
  });
  await assert.rejects(api.put("p:i", documentJson, 2 ** 31, uuidv7()));
  assert.equal(calls, 0);
  assert.equal(api.pendingWrite(), undefined);
  assert.equal((await api.put("p:i", documentJson, 7, uuidv7())).revision, 8);
  assert.equal(calls, 1);
});

test("API replay lane retains exact current body after 503 and blocks edited drafts until replay", async (t) => {
  const bodies: unknown[] = []; let attempts = 0;
  t.mock.method(globalThis, "fetch", async (_path: string, init: RequestInit) => {
    bodies.push(init.body);
    if (++attempts === 1) return new Response("lost reply", { status: 503 });
    return response(PutResult.binCodec(), new PutResult("p:i", 8, metadata, true));
  });
  await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000001"), NetworkError);
  await assert.rejects(api.put("p:i", "edited", 7, "0193e8d5-6f5c-7a1b-8c2d-000000000002"));
  assert.equal(bodies.length, 1); assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000001");
  await api.retryPendingWrite(); assert.deepEqual(bodies[0], bodies[1]); assert.equal(api.pendingWrite(), undefined);
});

test("API session auth loss clears pending but an unreadable success keeps it uncertain", async (t) => {
  t.mock.method(globalThis, "fetch", async () => Response.json({}));
  await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000003"), ApiError);
  assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000003");
  t.mock.method(globalThis, "fetch", async () => unauthorized());
  await assert.rejects(api.whoami(currentRequest), AuthError); assert.equal(api.pendingWrite(), undefined);
});

for (const status of [200, 401]) test(`superseded domain HTTP ${status} replies cannot affect replacement-session recovery`, async (t) => {
  for (const returnToOriginal of [false, true]) {
    api.clearSessionWrites();
    t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), identity));
    await api.whoami(currentRequest);
    let release: ((value: Response) => void) | undefined;
    t.mock.method(globalThis, "fetch", () => new Promise<Response>((resolve) => { release = resolve; }));
    const old = api.get("p:i");
    t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), new Identity("replacement", "human", "new-session", "agent-activity")));
    await api.whoami(currentRequest);
    if (returnToOriginal) {
      t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), identity));
      await api.whoami(currentRequest);
    }
    t.mock.method(globalThis, "fetch", async () => new Response("unavailable", { status: 503 }));
    await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000004"), NetworkError);
    assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000004");
    assert.ok(release !== undefined);
    release(status === 200 ? response(Item.binCodec(), new Item("p:i", 7, new DocumentPayload(documentJson), metadata)) : unauthorized());
    await assert.rejects(old, error => error instanceof Error && !(error instanceof AuthError), "a superseded response is not current-session authentication loss");
    assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000004");
  }
  api.clearSessionWrites();
});

test("current domain HTTP 401 still clears pending session writes", async (t) => {
  api.clearSessionWrites();
  t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), identity));
  await api.whoami(currentRequest);
  t.mock.method(globalThis, "fetch", async () => new Response("unavailable", { status: 503 }));
  await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000005"), NetworkError);
  assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000005");
  t.mock.method(globalThis, "fetch", async () => unauthorized());
  await assert.rejects(api.get("p:i"), AuthError);
  assert.equal(api.pendingWrite(), undefined);
});

test("superseded identity replies cannot clear the replacement session's pending write", async (t) => {
  for (const status of [200, 401]) {
    api.clearSessionWrites();
    t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), identity));
    await api.whoami(currentRequest);
    let release: ((value: Response) => void) | undefined;
    t.mock.method(globalThis, "fetch", () => new Promise<Response>((resolve) => { release = resolve; }));
    let isCurrent = true;
    const old = api.whoami(() => isCurrent);
    isCurrent = false;
    t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), new Identity("replacement", "human", "new-session", "agent-activity")));
    await api.whoami(currentRequest);
    t.mock.method(globalThis, "fetch", async () => new Response("unavailable", { status: 503 }));
    await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000006"), NetworkError);
    assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000006");
    assert.ok(release !== undefined);
    release(status === 200 ? response(Identity.binCodec(), identity) : unauthorized());
    await assert.rejects(old, error => error instanceof Error && !(error instanceof AuthError));
    assert.equal(api.pendingWrite()?.requestId, "0193e8d5-6f5c-7a1b-8c2d-000000000006", "stale identity/auth failure must not discard the new session's recovery payload");
  }
  api.clearSessionWrites();
});

test("WebSocket auth loss and observed identity changes discard the previous session's pending lane", async (t) => {
  t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), identity));
  await api.whoami(currentRequest);
  t.mock.method(globalThis, "fetch", async () => new Response("offline", { status: 503 }));
  await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000007"), NetworkError);
  api.clearSessionWrites(); assert.equal(api.pendingWrite(), undefined);
  t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), identity));
  await api.whoami(currentRequest);
  t.mock.method(globalThis, "fetch", async () => new Response("offline", { status: 503 }));
  await assert.rejects(api.put("p:i", documentJson, 7, "0193e8d5-6f5c-7a1b-8c2d-000000000007"), NetworkError);
  t.mock.method(globalThis, "fetch", async () => response(Identity.binCodec(), new Identity("other", "human", "other-token", "agent-activity")));
  await api.whoami(currentRequest); assert.equal(api.pendingWrite(), undefined);
});

// J1, specification R38, R39, R41: the client of the unified search over the generated codecs.
import { RetrievalUnavailable, type FindQuery } from "../src/api.ts";
import {
  FindDescription, FindEvidence, FindEvidenceKind, FindMark, FindRecord, FindResult, RetrievalMode,
} from "../../generated/typescript/haystack/api/index.ts";
/** The hybrid answer with evidence of the specification's section 10, as the server writes it. */
const HYBRID_ANSWER = '{"records":[{"summary":{"key":"ponygirls:fact-staging-deploy-rollback","project":"ponygirls","item":"fact-staging-deploy-rollback","revision":4,"title":"Staging deploys: how to roll back","docType":"fact","status":"actual","importance":"high","humanAttention":"cleared","tags":["deploy","runbook","staging"],"modifiedAt":"2026-12-02T15:48:31Z","modifiedBy":"pavel-agent"},"score":"0.032786885245901639344262295082","description":{"text":"Steps for the rollback of a failed deploy on the staging host.","cut":false},"evidence":[{"kind":"Words","field":"description","pointer":"/description","revision":4,"excerpt":"Steps for the rollback of a failed deploy on the staging host.","cutBefore":false,"cutAfter":false,"marks":[{"start":14,"end":22},{"start":23,"end":25},{"start":26,"end":27},{"start":28,"end":34},{"start":35,"end":41}]},{"kind":"Meaning","field":"title","pointer":"/title","revision":4,"excerpt":"Staging deploys: how to roll back","cutBefore":false,"cutAfter":false,"marks":[]}]}],"cursor":null,"mode":"Hybrid","defaulted":true,"fallbackReason":null,"relevanceOrdered":true,"total":"1","nearestPerText":100,"pending":"0"}';
const firstPage: FindQuery = { query: "type:fact rollback of a failed deploy", limit: 20, cursor: undefined, sort: { field: "modified-at", direction: "desc" }, preferRelevance: true };
const summary = new Summary("p:i", "p", "i", 2, "Title", "todo", "actual", "high", "required", ["mcp"], metadata.modifiedAt, "op");

test("J1: find sends the query, the limit, the cursor, the column order and the relevance preference, and always asks for evidence", async (t) => {
  const requests: Array<{ path: string; method: string; body: unknown }> = [];
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    requests.push({ path, method: init.method!, body: requestBody(path, init) });
    return response(FindResult.binCodec(), FindResult.jsonCodec().decode(context, JSON.parse(HYBRID_ANSWER)));
  });
  await api.find(firstPage);
  await api.find({ query: "tag:nix", limit: 100, cursor: "opaque", sort: { field: "title", direction: "asc" }, preferRelevance: false });
  assert.deepEqual(requests, [
    { path: "/api/v1/find", method: "POST", body: { query: firstPage.query, limit: 20, cursor: null, sort: { field: "modified-at", direction: "desc" }, preferRelevance: true, evidence: true } },
    { path: "/api/v1/find", method: "POST", body: { query: "tag:nix", limit: 100, cursor: "opaque", sort: { field: "title", direction: "asc" }, preferRelevance: false, evidence: true } },
  ]);
});

test("J1: find reads every member of a relevance-ordered answer: mode, default, total, score as text, description, evidence with its marks", async (t) => {
  t.mock.method(globalThis, "fetch", async () => response(FindResult.binCodec(), FindResult.jsonCodec().decode(context, JSON.parse(HYBRID_ANSWER))));
  assert.deepEqual(await api.find(firstPage), {
    records: [{
      summary: { project: "ponygirls", item: "fact-staging-deploy-rollback", revision: 4, title: "Staging deploys: how to roll back", type: "fact", status: "actual",
        importance: "high", humanAttention: "cleared", tags: ["deploy", "runbook", "staging"], modifiedAt: "2026-12-02T15:48:31Z", modifiedBy: "pavel-agent" },
      score: "0.032786885245901639344262295082",
      description: { text: "Steps for the rollback of a failed deploy on the staging host.", cut: false },
      evidence: [
        { kind: "Words", field: "description", pointer: "/description", revision: 4, excerpt: "Steps for the rollback of a failed deploy on the staging host.", cutBefore: false, cutAfter: false,
          marks: [{ start: 14, end: 22 }, { start: 23, end: 25 }, { start: 26, end: 27 }, { start: 28, end: 34 }, { start: 35, end: 41 }] },
        { kind: "Meaning", field: "title", pointer: "/title", revision: 4, excerpt: "Staging deploys: how to roll back", cutBefore: false, cutAfter: false, marks: [] },
      ],
    }],
    cursor: undefined, mode: "Hybrid", defaulted: true, fallbackReason: undefined, relevanceOrdered: true, total: 1, nearestPerText: 100, pending: 0,
  });
});

test("J1: find reads a column-ordered answer without search text, a defaulted lexical answer with its reason, and a cursor", async (t) => {
  const answers = [
    new FindResult([new FindRecord(summary, undefined, new FindDescription("Beginning", true), [])], "next", undefined, false, undefined, false, undefined, undefined, 0n),
    new FindResult([new FindRecord(summary, "0.016393442622950819672131147541", new FindDescription("", false),
      [new FindEvidence(FindEvidenceKind.Words, "tags", "/tags/0", 2, "mcp", false, false, [new FindMark(0, 3)])])],
      undefined, RetrievalMode.Lexical, true, "query embedding failed", true, 41n, undefined, 3n),
  ];
  t.mock.method(globalThis, "fetch", async () => response(FindResult.binCodec(), answers.shift()!));
  const column = await api.find({ ...firstPage, query: "tag:mcp" });
  assert.deepEqual([column.cursor, column.mode, column.defaulted, column.fallbackReason, column.relevanceOrdered, column.total, column.nearestPerText, column.pending],
    ["next", undefined, false, undefined, false, undefined, undefined, 0]);
  assert.deepEqual(column.records[0], { summary: { project: "p", item: "i", revision: 2, title: "Title", type: "todo", status: "actual", importance: "high",
    humanAttention: "required", tags: ["mcp"], modifiedAt: metadata.modifiedAt, modifiedBy: "op" }, score: undefined, description: { text: "Beginning", cut: true }, evidence: [] });
  const lexical = await api.find(firstPage);
  assert.deepEqual([lexical.mode, lexical.defaulted, lexical.fallbackReason, lexical.relevanceOrdered, lexical.total, lexical.nearestPerText, lexical.pending],
    ["Lexical", true, "query embedding failed", true, 41, undefined, 3]);
  assert.deepEqual(lexical.records[0]!.evidence, [{ kind: "Words", field: "tags", pointer: "/tags/0", revision: 2, excerpt: "mcp", cutBefore: false, cutAfter: false, marks: [{ start: 0, end: 3 }] }]);
});

test("J1: a refusal of find with one of the two fixed messages is a refusal; every other 503 is an outage; diagnostics and cursor faults are kept", async (t) => {
  const fault = (status: number, code: string, message: string, spans: Span[]) => response(Failure.binCodec(), new Failure(code, message, spans, undefined), status);
  for (const reason of ["semantic retrieval is not configured; lexical-only capability", "query embedding failed"]) {
    t.mock.method(globalThis, "fetch", async () => fault(503, "unavailable", reason, []));
    await assert.rejects(api.find(firstPage), (error: unknown) => error instanceof RetrievalUnavailable && error.reason === reason);
  }
  t.mock.method(globalThis, "fetch", async () => fault(503, "unavailable", "unavailable", []));
  await assert.rejects(api.find(firstPage), NetworkError);
  for (const status of [502, 503, 504]) {
    t.mock.method(globalThis, "fetch", async () => new Response("gateway", { status }));
    await assert.rejects(api.find(firstPage), NetworkError);
  }
  t.mock.method(globalThis, "fetch", async () => fault(400, "invalid-query", "invalid query", [new Span("mode directive given twice", 20, 31)]));
  await assert.rejects(api.find(firstPage), (error: unknown) => error instanceof ApiError && error.code === "invalid-query" && error.spans?.[0]?.message === "mode directive given twice" && error.spans[0].start === 20);
  t.mock.method(globalThis, "fetch", async () => fault(400, "invalid-cursor", "invalid cursor", []));
  await assert.rejects(api.find({ ...firstPage, cursor: "stale" }), (error: unknown) => error instanceof ApiError && error.code === "invalid-cursor");
  t.mock.method(globalThis, "fetch", async () => unauthorized());
  await assert.rejects(api.find(firstPage), AuthError);
});

test("J1: an answer of find that contradicts its contract is a bad response, not a result", async (t) => {
  const record = (evidence: FindEvidence[]) => new FindRecord(summary, "0.016393442622950819672131147541", undefined, evidence);
  const words = (marks: FindMark[]) => new FindEvidence(FindEvidenceKind.Words, "title", "/title", 2, "Title", false, false, marks);
  const hybrid = FindResult.jsonCodec().decode(context, JSON.parse(HYBRID_ANSWER));
  const badMode = encodeUeba(FindResult.binCodec(), hybrid);
  const semantic = encodeUeba(FindResult.binCodec(), hybrid.with({ mode: RetrievalMode.Semantic }));
  const tag = badMode.findIndex((byte, index) => byte !== semantic[index]);
  assert.notEqual(tag, -1);
  badMode[tag] = 255;
  const contradictions: Array<[string, unknown]> = [
    ["a relevance-ordered answer without a total", FindResult.jsonCodec().encode(context, new FindResult([], undefined, RetrievalMode.Hybrid, true, undefined, true, undefined, 100, 0n))],
    ["a total in a column-ordered answer", FindResult.jsonCodec().encode(context, new FindResult([], undefined, undefined, false, undefined, false, 3n, undefined, 0n))],
    ["a mark beyond its excerpt", FindResult.jsonCodec().encode(context, new FindResult([record([words([new FindMark(3, 6)])])], undefined, RetrievalMode.Lexical, false, undefined, true, 1n, undefined, 0n))],
    ["marks out of order", FindResult.jsonCodec().encode(context, new FindResult([record([words([new FindMark(2, 4), new FindMark(1, 2)])])], undefined, RetrievalMode.Lexical, false, undefined, true, 1n, undefined, 0n))],
    ["an empty mark", FindResult.jsonCodec().encode(context, new FindResult([record([words([new FindMark(2, 2)])])], undefined, RetrievalMode.Lexical, false, undefined, true, 1n, undefined, 0n))],
    ["a score in a column-ordered answer", FindResult.jsonCodec().encode(context, new FindResult([record([])], undefined, undefined, false, undefined, false, undefined, undefined, 0n))],
    ["a relevance-ordered record without a score", FindResult.jsonCodec().encode(context, new FindResult([new FindRecord(summary, undefined, undefined, [])], undefined, RetrievalMode.Lexical, false, undefined, true, 1n, undefined, 0n))],
    ["a score that is no decimal of 30 fractional digits", FindResult.jsonCodec().encode(context, new FindResult([new FindRecord(summary, "0.0164", undefined, [])], undefined, RetrievalMode.Lexical, false, undefined, true, 1n, undefined, 0n))],
    ["a hybrid answer that does not say how many nearest records it takes", { ...JSON.parse(HYBRID_ANSWER), nearestPerText: null }],
    ["a lexical answer that names nearest records", { ...JSON.parse(HYBRID_ANSWER), mode: "Lexical" }],
    ["an unknown mode", badMode],
    ["a negative count", { ...JSON.parse(HYBRID_ANSWER), pending: "-1" }],
    ["no records member", badMode.slice(0, 1)],
  ];
  for (const [name, body] of contradictions) {
    const reply = body instanceof Uint8Array ? binary(new Uint8Array(body)) : response(FindResult.binCodec(), FindResult.jsonCodec().decode(context, body));
    t.mock.method(globalThis, "fetch", async () => reply);
    await assert.rejects(api.find(firstPage), (error: unknown) => error instanceof ApiError && error.message === "bad response", name);
  }
});

test("J1: a changed query is analysed by the route of the unified language", async (t) => {
  const requests: Array<{ path: string; method: string; body: unknown }> = [];
  const replies = [response(AnalyzeResult.binCodec(), new AnalyzeResult(true, [])),
    response(AnalyzeResult.binCodec(), new AnalyzeResult(false, [new Span("mode must be lexical, semantic, or hybrid", 12, 16)]))];
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    requests.push({ path, method: init.method!, body: requestBody(path, init) }); return replies.shift()!;
  });
  assert.deepEqual(await api.findAnalyze("deploy mode:lexical"), { valid: true, diagnostics: [] });
  const refused = await api.findAnalyze("deploy mode:fast");
  assert.equal(refused.valid, false);
  assert.deepEqual(refused.diagnostics.map((d) => [d.message, d.start, d.end]), [["mode must be lexical, semantic, or hybrid", 12, 16]]);
  assert.deepEqual(requests, [
    { path: "/api/v1/find-analyze", method: "POST", body: { query: "deploy mode:lexical", caret: 19 } },
    { path: "/api/v1/find-analyze", method: "POST", body: { query: "deploy mode:fast", caret: 16 } },
  ]);
});
