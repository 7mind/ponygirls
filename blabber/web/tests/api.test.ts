/** The HTTP client against the bridge of the in-memory service: the exact request, the actor, refusals by code and reason. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { RoomsResult } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { ACTOR_HEADER, Api, ApiFailure, FAILURE_CODE, FAILURE_REASON, NetworkFailure, VERSION_HEADER } from "../src/api.ts";
import { PROTOCOL_VERSION } from "../src/wire.ts";
import { FAILURE_CODES } from "../../api-shapes/shapes.ts";
import { browserFetch, openWorld } from "./support.ts";

const signal = () => new AbortController().signal;

test("whoami and versions without the actor, every other route with it; the version header on each", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const seen: Array<{ path: string; actor: string | null; version: string | null }> = [];
    const recording: typeof fetch = (input, init) => {
      const headers = new Headers(init?.headers);
      assert.equal(headers.get("Accept"), UEBA_MEDIA_TYPE);
      assert.equal(headers.get("Content-Type"), init?.method === "POST" ? UEBA_MEDIA_TYPE : null);
      if (String(input).endsWith("/join")) {
        assert.ok(init?.body instanceof Uint8Array);
        assert.deepEqual(decodeUeba(JoinRequest.binCodec(), init.body), new JoinRequest("deploy-sync", "", undefined));
      }
      seen.push({ path: new URL(String(input)).pathname, actor: headers.get(ACTOR_HEADER), version: headers.get(VERSION_HEADER) });
      return browserFetch(alice.cookie, world.bridge.origin)(input, init);
    };
    const api = new Api(recording, world.bridge.origin);
    const identity = await api.call("whoami", null, undefined, signal());
    assert.equal(identity.userId, "alice");
    assert.ok(identity.limits.historyLimit > 0, "the limits come from Identity.limits");
    await api.call("versions", null, undefined, signal());
    await api.call("rooms", identity.actor, undefined, signal());
    await api.call("join", identity.actor, new JoinRequest("deploy-sync", "", undefined), signal());
    await api.call("history", identity.actor, new HistoryRequest("deploy-sync", undefined, undefined, 10, false), signal());
    assert.deepEqual(seen.map((entry) => [entry.path, entry.actor === identity.actor, entry.version]), [
      ["/api/v1/whoami", false, PROTOCOL_VERSION], ["/api/versions", false, PROTOCOL_VERSION], ["/api/v1/rooms", true, PROTOCOL_VERSION],
      ["/api/v1/join", true, PROTOCOL_VERSION], ["/api/v1/history", true, PROTOCOL_VERSION]]);
    await assert.rejects(api.call("whoami", identity.actor, undefined, signal()), /takes no actor/);
  } finally { await world.close(); }
});

test("refusals carry code and reason; the page never reads the message to tell them apart", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const api = alice.api;
    const identity = await api.call("whoami", null, undefined, signal());
    const missing = await api.call("history", identity.actor, new HistoryRequest("nowhere", undefined, undefined, 10, false), signal()).catch((error: unknown) => error);
    assert.ok(missing instanceof ApiFailure && missing.is(FAILURE_CODE.notFound) && missing.reason === null && missing.status === 404);
    const other = world.signIn("bob");
    const mismatch = await api.call("rooms", (await other.api.call("whoami", null, undefined, signal())).actor, undefined, signal()).catch((error: unknown) => error);
    assert.ok(mismatch instanceof ApiFailure && mismatch.is(FAILURE_CODE.conflict, FAILURE_REASON.actorMismatch) && mismatch.status === 409);
    world.service.signOut(alice.cookie.value);
    const signedOut = await api.call("whoami", null, undefined, signal()).catch((error: unknown) => error);
    assert.ok(signedOut instanceof ApiFailure && signedOut.is(FAILURE_CODE.unauthorized));
    const unreachable = await new Api(() => Promise.reject(new TypeError("connection refused")), world.bridge.origin).call("whoami", null, undefined, signal()).catch((error: unknown) => error);
    assert.ok(unreachable instanceof NetworkFailure);
  } finally { await world.close(); }
});

// Reject both mislabeled legacy bodies and damaged binary values, never treating them as refusals of the contract.
const ACTOR = "actor-of-alice";
function stubbed(status: number, body: BodyInit, contentType = UEBA_MEDIA_TYPE): Api {
  return new Api(async () => new Response(body, { status, headers: { "Content-Type": contentType } }), "http://blabber.example");
}
async function failureOf(work: Promise<unknown>): Promise<unknown> {
  try { await work; } catch (error) { return error; }
  return assert.fail("the call succeeded");
}
function assertInvalid(error: unknown, status: number, label: string): void {
  assert.ok(!(error instanceof ApiFailure), `${label}: not a refusal of the contract`);
  assert.ok(error instanceof NetworkFailure, `${label}: treated as no answer`);
  assert.deepEqual([(error as { code?: unknown }).code, (error as { status?: unknown }).status], ["invalid-response", status], label);
}

test("a refusal body that is not a Failure of the contract is invalid-response, never a refusal; a Failure is the server's refusal", async () => {
  const failure = encodeUeba(Failure.binCodec(), new Failure("conflict", "nick is taken", "nick-taken"));
  const notFailures: Array<[string, number, BodyInit, string?]> = [
    ["the account plane's envelope on a chat route", 401, JSON.stringify({ error: { code: "unauthorized", message: "authentication required" } })],
    ["a missing code", 404, JSON.stringify({ message: "no such room", reason: null })],
    ["a message that is no string", 404, JSON.stringify({ code: "not-found", message: 404, reason: null })],
    ["an unknown code", 418, encodeUeba(Failure.binCodec(), new Failure("teapot", "short and stout", undefined))],
    ["truncated failure", 409, failure.slice(0, -1)],
    ["trailing failure bytes", 409, new Uint8Array([...failure, 0])],
    ["JSON refusal", 409, JSON.stringify({ code: "conflict", message: "nick is taken", reason: "nick-taken" }), "application/json"],
    ["binary with another media type", 409, failure, "application/json"],
    ["parameterized media type", 409, failure, `${UEBA_MEDIA_TYPE}; charset=utf-8`],
    ["an extra member", 409, JSON.stringify({ code: "conflict", message: "taken", reason: null, detail: "x" })],
    ["a proxy body", 502, "<html>bad gateway</html>", "text/html"],
  ];
  for (const [label, status, body, type] of notFailures) {
    assertInvalid(await failureOf(stubbed(status, body, type).call("history", ACTOR, new HistoryRequest("deploy-sync", undefined, undefined, 10, false), signal())), status, label);
  }
  const refusal = await failureOf(stubbed(409, failure).call("rooms", ACTOR, undefined, signal()));
  assert.ok(refusal instanceof ApiFailure && refusal.is(FAILURE_CODE.conflict, FAILURE_REASON.nickTaken) && refusal.status === 409);
});

test("an answer that is not exactly its route's result is invalid-response: the room list, a history page", async () => {
  const room = { id: "deploy-sync", topic: "", retentionDays: 30, lastSeq: 0, createdBy: "alice", createdAt: "2026-11-26T14:00:00.000Z", archivedAt: null, archivedBy: null };
  const entry = { room, member: true, joined: true, people: 1, agents: 0, peopleOnline: 1, agentsOnline: 0, lastVisibleAt: null, readSeq: null, unread: null, unreadDirect: null };
  const rooms: Array<[string, unknown]> = [["a count that is a string", { rooms: [{ ...entry, people: "1" }] }], ["member a string", { rooms: [{ ...entry, member: "yes" }] }],
    ["an extra member", { rooms: [entry], more: true }]];
  for (const [label, body] of rooms) assertInvalid(await failureOf(stubbed(200, JSON.stringify(body)).call("rooms", ACTOR, undefined, signal())), 200, `rooms: ${label}`);
  const histories: Array<[string, unknown]> = [["a head that is a string", { messages: [], head: "3", next: 0 }], ["no next", { messages: [], head: 3 }],
    ["a message without its sequence", { messages: [{ room: "deploy-sync", kind: "Chat", actor: "alice", sender: "alice/human", senderKind: "Human", agent: null, event: null, to: [],
      body: "hello", replyTo: null, createdAt: "2026-11-26T14:00:00.000Z" }], head: 1, next: 1 }]];
  for (const [label, body] of histories) {
    assertInvalid(await failureOf(stubbed(200, JSON.stringify(body)).call("history", ACTOR, new HistoryRequest("deploy-sync", undefined, undefined, 10, false), signal())), 200, `history: ${label}`);
  }
  const list = encodeUeba(RoomsResult.binCodec(), RoomsResult.jsonCodec().decode(BaboonCodecContext.Default, { rooms: [entry] }));
  const badFlag = list.slice();
  badFlag[badFlag.length - 1] = 2; // unreadDirect presence must be 0 or 1
  for (const response of [stubbed(200, JSON.stringify({ rooms: [entry] }), "application/json"), stubbed(200, list, "text/plain"),
    stubbed(200, badFlag), stubbed(200, list.slice(0, -1)), stubbed(200, new Uint8Array([...list, 0]))]) {
    assertInvalid(await failureOf(response.call("rooms", ACTOR, undefined, signal())), 200, "legacy, truncated or extra data");
  }
  const truncated = encodeUeba(HistoryResult.binCodec(), new HistoryResult([], 3, 0)).slice(0, -4);
  assertInvalid(await failureOf(stubbed(200, truncated).call("history", ACTOR, new HistoryRequest("deploy-sync", undefined, undefined, 10, false), signal())), 200, "no next");
  assert.deepEqual((await stubbed(200, list).call("rooms", ACTOR, undefined, signal())).rooms.map((listed) => listed.room.id), ["deploy-sync"]);
});

test("a chunked response is decoded in full, but an oversized stream is cancelled even without Content-Length", async () => {
  const list = encodeUeba(RoomsResult.binCodec(), new RoomsResult([]));
  const chunked = new ReadableStream<Uint8Array>({
    start(stream) { stream.enqueue(list.slice(0, 2)); stream.enqueue(list.slice(2)); stream.close(); },
  });
  assert.deepEqual((await stubbed(200, chunked).call("rooms", ACTOR, undefined, signal())).rooms, []);
  const chunk = new Uint8Array(1024 * 1024);
  let cancelled = false;
  let chunks = 0;
  const oversized = new ReadableStream<Uint8Array>({
    pull(stream) {
      if (++chunks > 256) stream.error(new Error("the client did not stop reading"));
      else stream.enqueue(chunk);
    },
    cancel() { cancelled = true; },
  });
  assertInvalid(await failureOf(stubbed(200, oversized).call("rooms", ACTOR, undefined, signal())), 200, "oversized stream");
  assert.ok(cancelled);
});

test("an unencodable request is rejected before sending, never silently rewritten", async () => {
  let requests = 0;
  const api = new Api(async () => { requests++; return new Response(); }, "");
  await assert.rejects(api.call("join", ACTOR, new JoinRequest("room", "half \ud800", undefined), signal()), { code: "invalid" });
  assert.equal(requests, 0);
});

test("the page's failure codes are the shared shapes' (the model's comment on Failure)", () => {
  assert.deepEqual(Object.values(FAILURE_CODE).sort(), [...FAILURE_CODES].sort());
});
