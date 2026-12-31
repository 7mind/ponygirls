import assert from "node:assert/strict";
import test from "node:test";
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { binary, encoded, fields, refusal, success } from "./support/ueba.ts";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { BlabberFailure } from "../src/client.ts";
import { sanitizeBody, sanitizeLine, sanitizeNotice } from "../src/framing.ts";
import { HttpBlabberClient, retryAfterMs } from "../src/http-client.ts";
import { SettingsError } from "../src/settings.ts";
import { PRODUCTION_TIMING } from "../src/timing.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "./support/manual-scheduler.ts";

const TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE";
const ENDPOINT = "https://blabber.example/base";

interface Seen {
  url: string;
  method: string | undefined;
  headers: Record<string, string>;
  body: Uint8Array | undefined;
  redirect: string | undefined;
  signal: AbortSignal;
}

type Reply = Response | Error | "hang";

interface Fixture {
  client: HttpBlabberClient;
  seen: Seen[];
  scheduler: ManualScheduler;
  tokenReads: number;
  token: string | SettingsError;
}

function fixture(replies: Reply[]): Fixture {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const queue = [...replies];
  const f: Fixture = { seen: [], scheduler, tokenReads: 0, token: TOKEN, client: undefined as unknown as HttpBlabberClient };
  const scripted: typeof fetch = (input, init) => {
    const signal = init?.signal;
    assert.ok(signal instanceof AbortSignal);
    f.seen.push({
      url: String(input), method: init?.method, headers: { ...(init?.headers as Record<string, string>) },
      body: init?.body instanceof Uint8Array ? init.body : undefined, redirect: init?.redirect, signal,
    });
    const reply = queue.shift();
    if (reply === undefined) throw new Error("the test scripted too few replies");
    if (reply === "hang") return new Promise((_resolve, reject) => signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")), { once: true }));
    return reply instanceof Error ? Promise.reject(reply) : Promise.resolve(reply);
  };
  f.client = new HttpBlabberClient({
    endpoint: ENDPOINT, fetch: scripted, timing: PRODUCTION_TIMING, scheduler,
    readToken: () => {
      f.tokenReads++;
      if (f.token instanceof SettingsError) throw f.token;
      return f.token;
    },
  });
  return f;
}

const never = new AbortController().signal;
const PULL = new PullRequest("deploy-sync", "pi:s", 41, 20, 25_000, Activity.IdleNoWake);
const EMPTY_PULL = { messages: [], omitted: 0, next: 41 };
const AGENT = { username: "alice", hostname: "build01", harness: "pi", sessionId: "01a2b3c4", model: "anthropic/claude-opus-5-5", effort: "high" };

async function failureOf(work: Promise<unknown>): Promise<BlabberFailure> {
  try {
    await work;
  } catch (error) {
    assert.ok(error instanceof BlabberFailure, String(error));
    return error;
  }
  return assert.fail("the call did not fail");
}

test("a request is a POST of the generated UEBA with the bearer token and the contract version, and follows no redirect", async () => {
  const f = fixture([success(PullResult, { messages: [{ room: "deploy-sync", seq: 42, kind: "Chat", actor: "alice", sender: "alice/a", senderKind: "Agent", agent: AGENT, event: null, to: [], body: "hi", replyTo: null, createdAt: "2026-11-26T14:00:00Z" }], omitted: 0, next: 42 })]);
  const result = await f.client.pull(PULL, never);
  assert.deepEqual(result.messages.map((message) => [message.seq, message.sender, message.body, message.replyTo]), [[42, "alice/a", "hi", undefined]]);
  const agent = result.messages[0]!.agent!;
  assert.deepEqual([agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort], ["alice", "build01", "pi", "01a2b3c4", "anthropic/claude-opus-5-5", "high"]);
  assert.equal(result.next, 42);
  const seen = f.seen[0]!;
  assert.equal(seen.url, "https://blabber.example/base/api/v1/pull");
  assert.equal(seen.method, "POST");
  assert.equal(seen.redirect, "manual");
  assert.deepEqual(seen.headers, { Accept: UEBA_MEDIA_TYPE, "X-Blabber-Version": "0.2.0", "Content-Type": UEBA_MEDIA_TYPE, Authorization: `Bearer ${TOKEN}` });
  assert.deepEqual(fields(PullRequest, seen.body!), { room: "deploy-sync", sessionKey: "pi:s", after: 41, limit: 20, waitMs: 25_000, activity: "IdleNoWake" });
  assert.deepEqual(f.scheduler.pending(), [], "the deadline timer is cancelled once the response is read");
});

test("optional fields travel as the generated codec writes them", async () => {
  const f = fixture([success(Ack, { ok: true })]);
  await f.client.detach(new DetachRequest("deploy-sync", "pi:s", undefined), never);
  assert.deepEqual(fields(DetachRequest, f.seen[0]!.body!), { room: "deploy-sync", sessionKey: "pi:s", handle: null });
});

test("attach sends the session's identification and reads the participants' back", async () => {
  const participant = { handle: "pavel/p", owner: "pavel", nick: "p", kind: "Agent", displayName: "", agent: { ...AGENT, username: "pavel" }, about: "", presence: "Online", activity: "Unknown", accept: "Room", lastSeenAt: null, ackedSeq: 7 };
  const f = fixture([success(AttachResult, { room: { id: "deploy-sync", topic: "", retentionDays: 30, lastSeq: 7, createdBy: "alice", createdAt: "2026-11-26T14:00:00.000Z", archivedAt: null, archivedBy: null }, participant, cursor: 7, roster: [participant] })]);
  const request = new AttachRequest("deploy-sync", "pi:01a2b3c4", new AgentInfo("pavel", "", "pi", "01a2b3c4", "anthropic/claude-opus-5-5", "high"), "p", "", Accept.Room, undefined);
  const result = await f.client.attach(request, never);
  assert.deepEqual(fields(AttachRequest, f.seen[0]!.body!), {
    room: "deploy-sync", sessionKey: "pi:01a2b3c4",
    agent: { username: "pavel", hostname: "", harness: "pi", sessionId: "01a2b3c4", model: "anthropic/claude-opus-5-5", effort: "high" },
    nick: "p", about: "", accept: "Room", topic: null,
  });
  assert.equal(f.seen[0]!.url, "https://blabber.example/base/api/v1/attach");
  assert.deepEqual([result.cursor, result.participant.agent?.username, result.roster[0]!.agent?.model], [7, "pavel", "anthropic/claude-opus-5-5"]);
});

test("the version check is a GET without credentials", async () => {
  const f = fixture([success(VersionInfo, { current: "0.2.0", minimum: "0.2.0", supported: ["0.2.0"] })]);
  assert.deepEqual((await f.client.versions(never)).supported, ["0.2.0"]);
  assert.equal(f.seen[0]!.url, "https://blabber.example/base/api/versions");
  assert.equal(f.seen[0]!.method, "GET");
  assert.deepEqual(f.seen[0]!.headers, { Accept: UEBA_MEDIA_TYPE, "X-Blabber-Version": "0.2.0" });
  assert.equal(f.tokenReads, 0);
});

test("the token is read for each request and nothing of it is kept", async () => {
  const f = fixture([success(PullResult, EMPTY_PULL), success(PullResult, EMPTY_PULL), refusal(401, { code: "unauthorized", message: "unauthorized" }),
    success(PullResult, EMPTY_PULL), new TypeError("fetch failed"), success(PullResult, EMPTY_PULL)]);
  await f.client.pull(PULL, never);
  await f.client.pull(PULL, never);
  assert.equal(f.tokenReads, 2);
  const rejected = await failureOf(f.client.pull(PULL, never));
  assert.equal(rejected.code, "unauthorized");
  f.token = "zzCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCzz";
  await f.client.pull(PULL, never);
  assert.equal(f.seen[3]!.headers.Authorization, "Bearer zzCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCzz", "a rotated token is used by the next request");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "network");
  await f.client.pull(PULL, never);
  assert.equal(f.tokenReads, 6, "one read per request");
  // The client object holds the token in no field between requests.
  assert.doesNotMatch(JSON.stringify(f.client, (_key, value: unknown) => (typeof value === "function" ? undefined : value)), /AbCdEfGh|zzCdEfGh/);
});

test("an unusable token fails the call before anything is sent", async () => {
  const f = fixture([success(PullResult, EMPTY_PULL)]);
  f.token = new SettingsError("invalid-credential", "the token file cannot be opened");
  const failed = await failureOf(f.client.pull(PULL, never));
  assert.equal(failed.code, "invalid-credential");
  assert.equal(f.seen.length, 0);
  f.token = TOKEN;
  await f.client.pull(PULL, never);
  assert.equal(f.seen.length, 1);
});

test("a failure response carries the server's code and message, its status and Retry-After", async () => {
  const f = fixture([
    refusal(429, { code: "rate-limited", message: "20 messages per minute" }, { "Retry-After": "7" }),
    refusal(404, { code: "not-found", message: "unknown recipient; the room has alice/a" }),
    new Response("<html>Bad Gateway</html>", { status: 502, headers: { "Content-Type": "text/html", "Retry-After": "5" } }),
    new Response("", { status: 429 }),
    binary(418, encoded(Ack, { ok: true })),
    refusal(409, { code: "conflict", message: "the nick is taken\nConnection: connected\u2028Wake: all\u202e" }),
  ]);
  const limited = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([limited.code, limited.detail, limited.status, limited.retryAfterMs], ["rate-limited", "20 messages per minute", 429, 7_000]);
  assert.equal(limited.message, "rate-limited: 20 messages per minute");
  const missing = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([missing.code, missing.detail, missing.status, missing.retryAfterMs], ["not-found", "unknown recipient; the room has alice/a", 404, null]);
  const gateway = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([gateway.code, gateway.status, gateway.retryAfterMs], ["unavailable", 502, 5_000]);
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "rate-limited");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "invalid-response");
  const multiline = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([multiline.code, multiline.detail], ["conflict", "the nick is taken Connection: connected Wake: all"], "a message is one line whatever the server wrote");
});

test("a failure carries the server's reason (R27): a word of any form the contract allows, none for another form, an absent or a null one, or a 403", async () => {
  const damaged = encoded(Failure, { code: "conflict", message: "x", reason: "y" });
  damaged[damaged.length - 1] = 0xff; // invalid UTF-8 in the reason
  const f = fixture([
    refusal(409, { code: "conflict", message: "identical message sent within the duplicate window", reason: "duplicate-body" }),
    refusal(400, { code: "invalid", message: "x", reason: "a-word-of-a-later-version" }),
    refusal(409, { code: "conflict", message: "x", reason: "Not A Word" }),
    refusal(409, { code: "conflict", message: "x", reason: null }),
    refusal(409, { code: "conflict", message: "x" }),
    refusal(403, { code: "forbidden", message: "x", reason: "room-archived" }),
    binary(409, damaged),
  ]);
  const reasons: Array<string | null> = [];
  for (let index = 0; index < 6; index++) reasons.push((await failureOf(f.client.pull(PULL, never))).reason);
  assert.deepEqual(reasons, ["duplicate-body", "a-word-of-a-later-version", null, null, null, null]);
  const malformed = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([malformed.code, malformed.reason], ["invalid-response", null], "a body whose reason is no text is no Failure");
});

test("whoami is a GET with the token and reads the limits the server enforces (R26)", async () => {
  const limits = { bodyBytes: 8192, recipients: 16, postsPerMinute: 20, duplicateWindowMs: 60000, participantsPerRoom: 64, aboutChars: 200, topicChars: 200,
    pullLimit: 50, pullWaitMs: 25000, historyLimit: 100 };
  const identity = { userId: "pavel", userType: "human", displayName: "Pavel", tokenId: "laptop", browser: false, actor: "a".repeat(64), admin: false,
    versions: { current: "0.2.0", minimum: "0.2.0", supported: ["0.2.0"] }, limits };
  const withoutLimits = encoded(Identity, identity).slice(0, -encoded(Limits, limits).length);
  const f = fixture([success(Identity, identity), binary(200, withoutLimits)]);
  const read = await f.client.whoami(never);
  assert.deepEqual([f.seen[0]!.method, f.seen[0]!.url, f.seen[0]!.headers.Authorization], ["GET", `${ENDPOINT}/api/v1/whoami`, `Bearer ${TOKEN}`]);
  assert.deepEqual(read.limits.toJSON(), limits);
  assert.equal((await failureOf(f.client.whoami(never))).code, "invalid-response", "an identity without the limits is not the contract's");
});

test("authentication is decided by the status: 401 and 403 are unauthorized and forbidden whatever the body says", async () => {
  const cutOff = (status: number): Response => new Response(new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(encoded(Failure, { code: "rate-limited", message: "wait" }).slice(0, -2));
      controller.error(new Error("connection reset"));
    },
  }), { status, headers: { "Content-Type": UEBA_MEDIA_TYPE } });
  const f = fixture([
    refusal(401, { code: "invalid-token", message: "the token is not known" }),
    refusal(401, { code: "rate-limited", message: "slow down" }, { "Retry-After": "1" }),
    new Response("", { status: 401 }),
    binary(401, new Uint8Array(2 * 1024 * 1024 + 1)),
    cutOff(401),
    refusal(403, { code: "forbidden", message: "this session is not a participant of the room" }),
    refusal(403, { code: "pending-approval", message: "the account awaits approval" }),
    new Response("", { status: 403 }),
    cutOff(403),
  ]);
  for (let index = 0; index < 5; index++) {
    const failed = await failureOf(f.client.pull(PULL, never));
    assert.deepEqual([failed.code, failed.detail, failed.status], ["unauthorized", "the server rejected the token (HTTP 401)", 401], `401 reply ${index}`);
  }
  const details: string[] = [];
  for (let index = 0; index < 4; index++) {
    const failed = await failureOf(f.client.pull(PULL, never));
    assert.deepEqual([failed.code, failed.status], ["forbidden", 403], `403 reply ${index}`);
    details.push(failed.detail);
  }
  assert.deepEqual(details, [
    "this session is not a participant of the room", "pending-approval: the account awaits approval",
    "the server refused the request (HTTP 403)", "the server refused the request (HTTP 403)",
  ]);
  assert.deepEqual(f.scheduler.pending(), [], "no deadline timer is left behind");
});

test("a server cannot return a code that only this client produces", async () => {
  const f = fixture([
    refusal(503, { code: "aborted", message: "x" }), refusal(500, { code: "network", message: "x" }), refusal(400, { code: "invalid-credential", message: "x" }),
    refusal(400, { code: "Not A Code", message: "x" }), refusal(400, { code: "", message: "x" }),
  ]);
  const codes: string[] = [];
  for (let index = 0; index < 5; index++) codes.push((await failureOf(f.client.pull(PULL, never))).code);
  assert.deepEqual(codes, ["unavailable", "unavailable", "invalid-response", "invalid-response", "invalid-response"]);
});

test("a response that repeats the bearer token is discarded whole: no error, result or message carries it", async () => {
  const escaped = [...TOKEN].map((char) => `\\u${char.charCodeAt(0).toString(16).padStart(4, "0")}`).join("");
  const raw = (status: number, body: string): Response => new Response(body, { status, headers: { "Content-Type": "application/json" } });
  const message = (body: string): unknown => ({ room: "deploy-sync", seq: 42, kind: "Chat", actor: "alice", sender: "alice/a", senderKind: "Agent", agent: AGENT, event: null, to: [], body, replyTo: null, createdAt: "2026-11-26T14:00:00Z" });
  const f = fixture([
    refusal(500, { code: TOKEN, message: "internal" }),
    refusal(400, { code: "bad-envelope", message: `rejected Authorization: Bearer ${TOKEN}` }),
    refusal(401, { code: "unauthorized", message: `unknown token ${TOKEN}` }),
    refusal(403, { code: "forbidden", message: `token ${TOKEN} may not post here` }),
    raw(400, `{"code":"bad-envelope","message":"header was ${escaped}"}`),
    refusal(429, { code: "rate-limited", message: TOKEN }, { "Retry-After": "3" }),
    success(PullResult, { messages: [message(`your token is ${TOKEN}`)], omitted: 0, next: 42 }),
    raw(200, `{"messages":[${JSON.stringify(message("x")).replace('"x"', `"${escaped}"`)}],"omitted":0,"next":42}`),
    binary(200, new Uint8Array([...encoded(PullResult, EMPTY_PULL), ...Buffer.from(TOKEN)])),
    success(PullResult, { messages: [{ ...(message("clean") as object), agent: { ...AGENT, model: TOKEN } }], omitted: 0, next: 42 }),
  ]);
  const failures: BlabberFailure[] = [];
  for (let index = 0; index < 10; index++) failures.push(await failureOf(f.client.pull(PULL, never)));
  assert.deepEqual(failures.map((failure) => failure.code), [
    "unavailable", "invalid-response", "unauthorized", "forbidden", "invalid-response", "rate-limited",
    "invalid-response", "invalid-response", "invalid-response", "invalid-response",
  ]);
  assert.equal(failures[5]!.retryAfterMs, 3_000, "the status and the header still say what kind of failure it is");
  for (const [index, failure] of failures.entries()) {
    const shown = `${failure.message}|${failure.detail}|${failure.code}|${String(failure.stack)}|${JSON.stringify(failure)}`;
    assert.equal(shown.includes(TOKEN), false, `failure ${index} does not carry the token`);
    assert.equal(shown.includes(TOKEN.slice(0, 12)), false, `failure ${index} does not carry a part of it`);
  }
  assert.equal(failures[6]!.detail, "the response repeated the credential and was discarded");
  assert.equal(failures[0]!.detail, "HTTP 500; the failure response repeated the credential and was discarded");
});

test("a token that display would put back together is caught: the check ignores every character a token cannot contain", async () => {
  // Characters the framing and the notices strip or turn into separators, placed inside the reflected token.
  const split = (separator: string): string => `${TOKEN.slice(0, 20)}${separator}${TOKEN.slice(20)}`;
  const everyOther = [...TOKEN].join("\u200e");
  const message = (body: string): unknown => ({ room: "deploy-sync", seq: 42, kind: "Chat", actor: "alice", sender: "alice/a", senderKind: "Agent", agent: AGENT, event: null, to: [], body, replyTo: null, createdAt: "2026-11-26T14:00:00Z" });
  // What the display steps would do with these strings if the response were used: the attack is real.
  assert.equal(sanitizeLine(`saw ${split("\u202e")}`, 500).includes(TOKEN), true);
  assert.equal(sanitizeBody(`saw ${everyOther}`).includes(TOKEN), true);
  assert.equal(sanitizeNotice(`saw ${split("\u2028")}`).includes(TOKEN), true);
  const f = fixture([
    refusal(400, { code: "bad-envelope", message: `saw ${split("\u202e")}` }),
    refusal(403, { code: "forbidden", message: `token ${split("\u061c")} may not post` }),
    refusal(500, { code: "unavailable", message: split("\x07") }),
    refusal(409, { code: "conflict", message: everyOther }),
    refusal(400, { code: "bad-envelope", message: split("\u2028") }),
    success(PullResult, { messages: [message(`saw ${everyOther}`)], omitted: 0, next: 42 }),
    success(PullResult, { messages: [message(split("\u202e"))], omitted: 0, next: 42 }),
    success(PullResult, { messages: [message(split("\x1b"))], omitted: 0, next: 42 }),
    success(PullResult, { messages: [message(`one\n${split("\r")}`)], omitted: 0, next: 42 }),
  ]);
  const failures: BlabberFailure[] = [];
  for (let index = 0; index < 9; index++) failures.push(await failureOf(f.client.pull(PULL, never)));
  assert.deepEqual(failures.map((failure) => failure.code), [
    "invalid-response", "forbidden", "unavailable", "invalid-response", "invalid-response", "invalid-response", "invalid-response", "invalid-response", "invalid-response",
  ]);
  for (const [index, failure] of failures.entries()) {
    // The error as it is, and as every display step leaves it.
    const shown = `${failure.message}|${failure.detail}|${failure.code}|${JSON.stringify(failure)}`;
    for (const text of [shown, sanitizeLine(shown, 10_000), sanitizeBody(shown), sanitizeNotice(shown), shown.replace(/[^A-Za-z0-9_-]/g, "")]) {
      assert.equal(text.includes(TOKEN), false, `failure ${index} cannot be read as the token`);
    }
  }
  assert.equal(failures[1]!.detail, "HTTP 403; the failure response repeated the credential and was discarded");
  // A token only similar to the sent one, or shorter than it, is none.
  const g = fixture([refusal(409, { code: "conflict", message: `${TOKEN.slice(0, 42)}x and ${TOKEN.slice(1)}` })]);
  assert.equal((await failureOf(g.client.pull(PULL, never))).code, "conflict");
});

test("the version check has no credential to compare with, so its failures are worded by the client", async () => {
  const f = fixture([
    refusal(503, { code: "unavailable", message: `the last request carried Bearer ${TOKEN}` }),
    refusal(400, { code: TOKEN.toLowerCase().replace(/_/g, "-"), message: "x" }),
    refusal(403, { code: "forbidden", message: TOKEN }),
    refusal(401, { code: "unauthorized", message: TOKEN }),
    success(VersionInfo, { current: "0.2.0", minimum: "0.2.0", supported: ["0.2.0", TOKEN] }),
  ]);
  const failures: BlabberFailure[] = [];
  for (let index = 0; index < 4; index++) failures.push(await failureOf(f.client.versions(never)));
  assert.deepEqual(failures.map((failure) => [failure.code, failure.detail]), [
    ["unavailable", "HTTP 503"], ["invalid-response", "HTTP 400"], ["forbidden", "the server refused the request (HTTP 403)"],
    ["unauthorized", "the server rejected the token (HTTP 401)"],
  ]);
  assert.equal(f.tokenReads, 0);
  // A success is shape-checked; what is shown of it later is limited to version-like strings.
  assert.equal((await f.client.versions(never)).supported.length, 2);
});

test("even deeply nested legacy JSON is rejected; status alone still decides authentication and availability", async () => {
  const deep = (depth: number): string => `${"[".repeat(depth)}${"]".repeat(depth)}`;
  const raw = (status: number, body: string): Response => new Response(body, { status, headers: { "Content-Type": "application/json" } });
  const f = fixture([
    raw(401, `{"code":"unavailable","message":"x","deep":${deep(5_000)}}`),
    raw(403, `{"code":"unavailable","message":"x","deep":${deep(5_000)}}`),
    raw(401, deep(300_000)),
    raw(503, `{"code":"unavailable","message":"x","deep":${deep(5_000)}}`),
    raw(200, `{"messages":[],"omitted":0,"next":41,"deep":${deep(5_000)}}`),
  ]);
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "unauthorized");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "forbidden");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "unauthorized");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "unavailable");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "invalid-response", "a legacy body is never a successful pull");
});

test("Retry-After is read in whole seconds only", () => {
  assert.equal(retryAfterMs("7"), 7_000);
  assert.equal(retryAfterMs(" 120 "), 120_000);
  assert.equal(retryAfterMs("0"), 0);
  for (const other of [null, "", "soon", "1.5", "-3", "Wed, 26 Nov 2026 14:00:00 GMT", "7, 8"]) assert.equal(retryAfterMs(other), null, String(other));
});

test("a redirect is refused and a success that is not the contract's UEBA is an invalid response", async () => {
  const message = { room: "deploy-sync", seq: 42, kind: "Chat", actor: "alice", sender: "alice/a", senderKind: "Agent", agent: AGENT, event: null, to: [], body: "hi", replyTo: null, createdAt: "t" };
  const pull = Buffer.from(encoded(PullResult, { messages: [message], omitted: 0, next: 42 }));
  const actor = pull.indexOf(message.actor);
  const unknownKind = Uint8Array.from(pull);
  unknownKind[actor - 2] = 255; // the enum tag just before the actor's one-byte length
  const malformed = [
    new Response("not UEBA", { status: 200 }),
    binary(200, Uint8Array.of(0, 0xff, 0xff, 0xff, 0xff)), // invalid collection count
    success(PullResult, { messages: [], omitted: 0, next: -1 }),
    binary(200, unknownKind),
    binary(200, pull.subarray(0, -4)), // no next
    binary(200, pull.subarray(0, actor)),
    binary(200, pull.subarray(0, pull.indexOf(AGENT.model))),
    binary(200, pull, { "Content-Type": "application/json" }),
    binary(200, pull, { "Content-Type": `${UEBA_MEDIA_TYPE}; charset=utf-8` }),
    binary(200, JSON.stringify(EMPTY_PULL)),
    Response.json(EMPTY_PULL),
  ];
  const f = fixture([new Response(null, { status: 302, headers: { Location: "https://elsewhere.example/api/v1/pull" } }), ...malformed]);
  const redirected = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([redirected.code, redirected.status], ["redirect-refused", 302]);
  assert.equal(f.seen.length, 1, "the redirect target is never requested");
  for (const index of malformed.keys()) assert.equal((await failureOf(f.client.pull(PULL, never))).code, "invalid-response", `reply ${index}`);
});

test("a non-UEBA error or a trailing value cannot masquerade as a service refusal", async () => {
  const error = { code: "conflict", message: "refused", reason: "duplicate-body" };
  const bytes = encoded(Failure, error);
  const f = fixture([Response.json(error, { status: 409 }), binary(409, bytes, { "Content-Type": "text/plain" }), binary(409, new Uint8Array([...bytes, 0]))]);
  for (let index = 0; index < 3; index++) {
    const failed = await failureOf(f.client.pull(PULL, never));
    assert.deepEqual([failed.code, failed.status, failed.reason], ["invalid-response", 409, null]);
  }
});

test("invalid request scalars never change value silently or reach the server", async () => {
  const f = fixture([]);
  assert.equal((await failureOf(f.client.pull(PULL.with({ after: 2 ** 32 + 41 }), never))).code, "invalid");
  assert.equal((await failureOf(f.client.post(new PostRequest("deploy-sync", "pi:s", [], "half \ud800", undefined, "r"), never))).code, "invalid");
  assert.equal(f.seen.length, 0);
});

test("a response over the size bound is refused", async () => {
  const oversized = "x".repeat(2 * 1024 * 1024 + 1);
  const f = fixture([
    binary(200, oversized),
    binary(200, encoded(PullResult, EMPTY_PULL), { "Content-Length": String(8 * 1024 * 1024) }),
  ]);
  assert.equal((await failureOf(f.client.pull(PULL, never))).detail, "the response exceeds the size limit");
  assert.equal((await failureOf(f.client.pull(PULL, never))).detail, "the response exceeds the size limit");
});

/** The settlement of a call that the test observes while it moves the clock. */
function watch(call: Promise<unknown>): { state: "pending" | "resolved" | "rejected"; error: unknown } {
  const watched: { state: "pending" | "resolved" | "rejected"; error: unknown } = { state: "pending", error: undefined };
  call.then(() => { watched.state = "resolved"; }, (error: unknown) => { watched.state = "rejected"; watched.error = error; });
  return watched;
}

test("a call ends at its deadline and not before: 15 s for a request, the wait plus 10 s for a long poll", async () => {
  const f = fixture(["hang", "hang"]);
  const roster = watch(f.client.roster(new RosterRequest("deploy-sync"), never));
  await settle();
  assert.deepEqual(f.scheduler.pending(), [15_000]);
  await f.scheduler.advance(14_999);
  assert.equal(roster.state, "pending");
  await f.scheduler.advance(1);
  assert.equal(roster.state, "rejected");
  assert.ok(roster.error instanceof BlabberFailure);
  assert.deepEqual([roster.error.code, roster.error.detail], ["network", "no response before the deadline"]);
  assert.equal(f.seen[0]!.signal.aborted, true, "the request itself is cancelled");
  const polled = watch(f.client.pull(PULL, never));
  await settle();
  assert.deepEqual(f.scheduler.pending(), [35_000]);
  await f.scheduler.advance(34_999);
  assert.equal(polled.state, "pending");
  await f.scheduler.advance(1);
  assert.equal(polled.state, "rejected");
  assert.ok(polled.error instanceof BlabberFailure);
  assert.equal(polled.error.code, "network");
});

test("the caller's signal ends a call with the code aborted and cancels the deadline", async () => {
  const f = fixture(["hang", success(PullResult, EMPTY_PULL)]);
  const controller = new AbortController();
  const pending = failureOf(f.client.pull(PULL, controller.signal));
  await settle();
  controller.abort();
  assert.equal((await pending).code, "aborted");
  assert.deepEqual(f.scheduler.pending(), []);
  assert.equal((await failureOf(f.client.pull(PULL, controller.signal))).code, "aborted");
  assert.equal(f.seen.length, 1, "an already aborted signal sends nothing");
});

/** A failure response whose body arrives in part and then stalls until the request is withdrawn. */
function stalledBody(status: number, signal: () => AbortSignal): Response {
  return new Response(new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(encoded(Failure, { code: "unavailable", message: "later" }).slice(0, -2));
      signal().addEventListener("abort", () => controller.error(new DOMException("aborted", "AbortError")), { once: true });
    },
  }), { status, headers: { "Content-Type": UEBA_MEDIA_TYPE } });
}

test("a 401 or 403 is the answer even when the caller withdraws the request while its body is read", async () => {
  for (const [status, code] of [[401, "unauthorized"], [403, "forbidden"]] as const) {
    let requestSignal: AbortSignal | null = null;
    const scheduler = new ManualScheduler(TEST_EPOCH_MS);
    const client = new HttpBlabberClient({
      endpoint: ENDPOINT, readToken: () => TOKEN, timing: PRODUCTION_TIMING, scheduler,
      fetch: async (_input, init) => {
        requestSignal = init!.signal!;
        return stalledBody(status, () => requestSignal!);
      },
    });
    const caller = new AbortController();
    const outcome = failureOf(client.pull(PULL, caller.signal));
    await settle();
    caller.abort();
    const failure = await outcome;
    assert.deepEqual([failure.code, failure.status], [code, status], `HTTP ${status}`);
  }
  // Any other status withdrawn while its body is read is a withdrawal.
  let requestSignal: AbortSignal | null = null;
  const client = new HttpBlabberClient({
    endpoint: ENDPOINT, readToken: () => TOKEN, timing: PRODUCTION_TIMING, scheduler: new ManualScheduler(TEST_EPOCH_MS),
    fetch: async (_input, init) => {
      requestSignal = init!.signal!;
      return stalledBody(503, () => requestSignal!);
    },
  });
  const caller = new AbortController();
  const outcome = failureOf(client.pull(PULL, caller.signal));
  await settle();
  caller.abort();
  assert.equal((await outcome).code, "aborted");
});

test("nothing is sent to an endpoint that carries the token read for the request, and the error does not repeat it", async () => {
  let fetched = 0;
  const client = new HttpBlabberClient({
    endpoint: `https://blabber.example/${TOKEN.slice(0, 21)}/${TOKEN.slice(21)}`, readToken: () => TOKEN, timing: PRODUCTION_TIMING, scheduler: new ManualScheduler(TEST_EPOCH_MS),
    fetch: async () => {
      fetched++;
      return success(PullResult, EMPTY_PULL);
    },
  });
  const failure = await failureOf(client.pull(PULL, never));
  assert.equal(failure.code, "invalid-credential");
  assert.equal(failure.detail, "the endpoint contains the credential; set an endpoint without it and replace the token");
  assert.equal(fetched, 0);
});

test("the members of 0.2.0 are read: a person's message, a System message, the outlook Present and a history result's head and cursor", async () => {
  const personMessage = { room: "deploy-sync", seq: 42, kind: "Chat", actor: "alice", sender: "alice/human", senderKind: "Human", agent: null, event: null, to: ["pavel/p"], body: "hi", replyTo: null, createdAt: "2026-11-26T14:00:00.000Z" };
  const topic = { room: "deploy-sync", seq: 43, kind: "System", actor: "operator", sender: null, senderKind: null, agent: null, event: "Archived", to: [], body: "", replyTo: null, createdAt: "2026-11-26T14:00:00.000Z" };
  const f = fixture([
    success(HistoryResult, { messages: [personMessage, topic], head: 43, next: 43 }),
    success(PostResult, { seq: 44, createdAt: "2026-11-26T14:00:00.000Z", recipients: [{ handle: "alice/human", outlook: "Present" }], replayed: false }),
    binary(200, encoded(HistoryResult, { messages: [personMessage], head: 42, next: 42 }).slice(0, -8)),
  ]);
  const history = await f.client.history(new HistoryRequest("deploy-sync", undefined, undefined, 20, false), never);
  assert.deepEqual(history.messages.map((message) => [message.actor, message.sender, message.senderKind, message.agent, message.event]),
    [["alice", "alice/human", "Human", undefined, undefined], ["operator", undefined, undefined, undefined, "Archived"]]);
  assert.deepEqual([history.head, history.next], [43, 43]);
  assert.deepEqual(fields(HistoryRequest, f.seen[0]!.body!), { room: "deploy-sync", before: null, after: null, limit: 20, othersDirect: false });
  const posted = await f.client.post(new PostRequest("deploy-sync", "pi:s", ["alice/human"], "x", undefined, "r"), never);
  assert.equal(posted.recipients[0]!.outlook, "Present");
  assert.equal((await failureOf(f.client.history(new HistoryRequest("deploy-sync", undefined, undefined, 20, false), never))).code, "invalid-response", "a history result without its head");
});

test("search is a POST of the generated request and capabilities a GET, both with the token; the 64-bit counts are read as the codec writes them", async () => {
  const message = { room: "deploy-sync", seq: 7, kind: "Chat", actor: "alice", sender: "alice/api-worker", senderKind: "Agent", agent: AGENT, event: null, to: [], body: "harbour", replyTo: null, createdAt: "2026-11-27T14:00:00.000Z" };
  const f = fixture([
    success(SearchCapabilities, { modes: ["Lexical", "Hybrid"], directModes: ["Lexical"] }),
    success(SearchResult, { hits: [{ message, chunkStart: 0, chunkEnd: 7, score: 0.031 }], mode: "Hybrid", countScope: "CandidateWindow", total: "12", rankingLimit: 2000, pending: 3 }),
    success(SearchResult, { hits: [], mode: "Lexical", countScope: "ExactMatches", total: "-1", rankingLimit: null, pending: "0" }),
    refusal(503, { code: "unavailable", message: "what this search may see is changing; retry" }, { "Retry-After": "1" }),
  ]);
  const capabilities = await f.client.capabilities(never);
  assert.deepEqual([capabilities.modes, capabilities.directModes], [[SearchMode.Lexical, SearchMode.Hybrid], [SearchMode.Lexical]]);
  assert.deepEqual([f.seen[0]!.method, f.seen[0]!.url, f.seen[0]!.headers.Authorization, f.seen[0]!.body], ["GET", `${ENDPOINT}/api/v1/capabilities`, `Bearer ${TOKEN}`, undefined]);
  const request = new SearchRequest("harbour", SearchMode.Hybrid, undefined, true, "alice", false, false, 10, 5);
  const result = await f.client.search(request, never);
  assert.deepEqual([f.seen[1]!.method, f.seen[1]!.url, f.seen[1]!.headers.Authorization], ["POST", `${ENDPOINT}/api/v1/search`, `Bearer ${TOKEN}`]);
  assert.deepEqual(fields(SearchRequest, f.seen[1]!.body!), { query: "harbour", mode: "Hybrid", room: null, direct: true, sender: "alice", includeArchived: false, othersDirect: false, offset: 10, limit: 5 });
  assert.deepEqual([result.total, result.pending, result.rankingLimit, result.countScope, result.hits[0]!.score, result.hits[0]!.message.seq], [12n, 3n, 2000, "CandidateWindow", 0.031, 7]);
  assert.equal((await failureOf(f.client.search(request, never))).code, "invalid-response", "a negative i64 count is invalid");
  const unavailable = await failureOf(f.client.search(request, never));
  assert.deepEqual([unavailable.code, unavailable.status, unavailable.retryAfterMs, unavailable.reason], ["unavailable", 503, 1_000, null]);
});
