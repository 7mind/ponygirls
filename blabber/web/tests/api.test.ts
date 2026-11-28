/** The HTTP client against the bridge of the in-memory service: the exact request, the actor, refusals by code and reason. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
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

// The client's reading of an answer, against a stubbed transport: an answer is read through its exact shape
// (blabber/api-shapes) before the generated decoder, which accepts any object. An answer that is not the contract's is the
// client's own failure (`invalid-response`, a NetworkFailure), never a refusal of the contract.
const ACTOR = "actor-of-alice";
function stubbed(status: number, text: string): Api {
  return new Api(async () => new Response(text, { status, headers: { "Content-Type": "application/json" } }), "http://blabber.example");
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
  const notFailures: Array<[string, number, string]> = [
    ["the account plane's envelope on a chat route", 401, JSON.stringify({ error: { code: "unauthorized", message: "authentication required" } })],
    ["a missing code", 404, JSON.stringify({ message: "no such room", reason: null })],
    ["a message that is no string", 404, JSON.stringify({ code: "not-found", message: 404, reason: null })],
    ["an unknown code", 418, JSON.stringify({ code: "teapot", message: "short and stout", reason: null })],
    ["an extra member", 409, JSON.stringify({ code: "conflict", message: "taken", reason: null, detail: "x" })],
    ["a body that is not JSON", 502, "<html>bad gateway</html>"],
  ];
  for (const [label, status, text] of notFailures) {
    assertInvalid(await failureOf(stubbed(status, text).call("history", ACTOR, new HistoryRequest("deploy-sync", undefined, undefined, 10, false), signal())), status, label);
  }
  const refusal = await failureOf(stubbed(409, JSON.stringify({ code: "conflict", message: "nick is taken", reason: "nick-taken" })).call("rooms", ACTOR, undefined, signal()));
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
  assert.deepEqual((await stubbed(200, JSON.stringify({ rooms: [entry] })).call("rooms", ACTOR, undefined, signal())).rooms.map((listed) => listed.room.id), ["deploy-sync"]);
});

test("the page's failure codes are the shared shapes' (the model's comment on Failure)", () => {
  assert.deepEqual(Object.values(FAILURE_CODE).sort(), [...FAILURE_CODES].sort());
});
