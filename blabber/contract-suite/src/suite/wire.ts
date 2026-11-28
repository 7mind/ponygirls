/**
 * The wire, for a world with raw HTTP access (`blabber/README.md`, "API"; design, sections 4.4, 4.5 and 7.1;
 * rulings R9, R10 and R16): routes without a credential, the version header, the credential and the actor header,
 * the kind of credential a route takes, and the exact encoding of a request. Requests are sent with `node:http`, so
 * that headers and bodies are exactly what the case writes.
 */
import assert from "node:assert/strict";
import { request as httpRequest, type OutgoingHttpHeaders } from "node:http";
import { request as httpsRequest } from "node:https";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ArchiveRequest, ArchiveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest, DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { JoinRequest, JoinRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { LeaveRequest, LeaveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest, MarkReadRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { PostRequest, PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest, PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { SayRequest, SayRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { FAILURE_CODE, FAILURE_STATUS, type FailureCode, PROTOCOL_VERSION } from "../client.ts";
import { ACTOR_HEADER, VERSION_HEADER } from "../http.ts";
import { CODEC_CONTEXT, type Codec, OPERATIONS } from "../operations.ts";
import { agent, attachRequest, head, type Scenario, sessionKey, unique, type WireAccess, wireOf } from "./world.ts";

interface Answer {
  status: number;
  json: unknown;
}

function send(wire: WireAccess, method: "GET" | "POST", path: string, headers: OutgoingHttpHeaders, body: string | undefined): Promise<Answer> {
  const url = new URL(path, wire.origin);
  const issue = url.protocol === "https:" ? httpsRequest : httpRequest;
  return new Promise((resolve, reject) => {
    const outgoing = issue(url, { method, headers: body === undefined ? headers : { ...headers, "Content-Length": Buffer.byteLength(body) } }, (response) => {
      const chunks: Buffer[] = [];
      response.on("data", (chunk: Buffer) => chunks.push(chunk));
      response.on("end", () => {
        const text = Buffer.concat(chunks).toString("utf8");
        try {
          resolve({ status: response.statusCode ?? 0, json: JSON.parse(text) });
        } catch (error) {
          reject(new Error(`a response that is not JSON (status ${response.statusCode}): ${String(error)}`));
        }
      });
      response.on("error", reject);
    });
    outgoing.on("error", reject);
    outgoing.end(body);
  });
}

function bearer(wire: WireAccess): OutgoingHttpHeaders {
  return { Authorization: `Bearer ${wire.token("first")}`, [VERSION_HEADER]: PROTOCOL_VERSION };
}

function postJson(wire: WireAccess, path: string, headers: OutgoingHttpHeaders, body: unknown): Promise<Answer> {
  return send(wire, "POST", path, { ...headers, "Content-Type": "application/json" }, JSON.stringify(body));
}

function encoded<T>(codec: Codec<T>, value: T): Record<string, unknown> {
  return codec.encode(CODEC_CONTEXT, value) as Record<string, unknown>;
}

/** A refusal without a reason: the member is present and null (ruling R27). */
function assertFailure(answer: Answer, code: FailureCode): void {
  const failure = answer.json as { code?: unknown; message?: unknown; reason?: unknown };
  assert.equal(failure.code, code, JSON.stringify(answer.json));
  assert.equal(typeof failure.message, "string");
  assert.equal(failure.reason, null, JSON.stringify(answer.json));
  assert.equal(answer.status, FAILURE_STATUS[code]);
}

export function wireCases(scenario: Scenario): void {
  scenario("health and versions answer without a credential, and ignore Host, Origin and the version header (R52); any other route of another host is forbidden", ["wire"], async (world) => {
    const wire = wireOf(world);
    const health = await send(wire, "GET", OPERATIONS.health.path, {}, undefined);
    assert.deepEqual([health.status, health.json], [200, { ok: true }]);
    const versions = await send(wire, "GET", OPERATIONS.versions.path, {}, undefined);
    assert.deepEqual([versions.status, versions.json], [200, { current: PROTOCOL_VERSION, minimum: PROTOCOL_VERSION, supported: [PROTOCOL_VERSION] }]);
    const elsewhere = { Host: "elsewhere.test", Origin: "https://elsewhere.test", [VERSION_HEADER]: "0.1.0" };
    for (const path of [OPERATIONS.health.path, OPERATIONS.versions.path]) assert.equal((await send(wire, "GET", path, elsewhere, undefined)).status, 200, path);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...bearer(wire), Host: "elsewhere.test" }, undefined), FAILURE_CODE.forbidden);
  });

  scenario("a version the server does not list, or two version headers, is version-mismatch; a request without the header is served", ["wire"], async (world) => {
    const wire = wireOf(world);
    const token = { Authorization: `Bearer ${wire.token("first")}` };
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...token, [VERSION_HEADER]: "0.1.0" }, undefined), FAILURE_CODE.versionMismatch);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...token, [VERSION_HEADER]: [PROTOCOL_VERSION, PROTOCOL_VERSION] }, undefined), FAILURE_CODE.versionMismatch);
    assert.equal((await send(wire, "GET", OPERATIONS.whoami.path, token, undefined)).status, 200);
  });

  scenario("a missing or unknown credential is unauthorized; two credentials (a bearer token beside a session cookie, two Authorization headers) are unauthorized, whether or not one is valid (R50)", ["wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const version = { [VERSION_HEADER]: PROTOCOL_VERSION };
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, version, undefined), FAILURE_CODE.unauthorized);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Authorization: `Bearer ${"A".repeat(43)}` }, undefined), FAILURE_CODE.unauthorized);
    const session = await wire.session("first");
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Cookie: `${session.cookie}x` }, undefined), FAILURE_CODE.unauthorized);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Cookie: session.cookie, Authorization: `Bearer ${wire.token("first")}` }, undefined), FAILURE_CODE.unauthorized);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Authorization: [`Bearer ${wire.token("first")}`, `Bearer ${wire.token("second")}`] }, undefined),
      FAILURE_CODE.unauthorized);
    // R49: the scheme in any case is the bearer scheme.
    for (const scheme of ["bearer", "BEARER"]) assert.equal((await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Authorization: `${scheme} ${wire.token("first")}` }, undefined)).status, 200, scheme);
  });

  scenario("a browser request without the actor, or with a malformed one, is invalid; whoami needs none", ["wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const session = await wire.session("first");
    const browser = { Cookie: session.cookie, Origin: wire.origin, [VERSION_HEADER]: PROTOCOL_VERSION };
    assertFailure(await send(wire, "GET", OPERATIONS.rooms.path, browser, undefined), FAILURE_CODE.invalid);
    assertFailure(await send(wire, "GET", OPERATIONS.rooms.path, { ...browser, [ACTOR_HEADER]: "not-an-actor" }, undefined), FAILURE_CODE.invalid);
    assert.equal((await send(wire, "GET", OPERATIONS.rooms.path, { ...browser, [ACTOR_HEADER]: session.actor }, undefined)).status, 200);
    assert.equal((await send(wire, "GET", OPERATIONS.whoami.path, browser, undefined)).status, 200);
  });

  scenario("a route used with the other kind of credential is forbidden", ["wire", "browsers"], async (world, room) => {
    const wire = wireOf(world);
    const alice = await agent(world, "first", room, "worker");
    const session = await wire.session("first");
    const browser = { Cookie: session.cookie, Origin: wire.origin, [ACTOR_HEADER]: session.actor, [VERSION_HEADER]: PROTOCOL_VERSION };
    const key = sessionKey();
    const forBrowser: ReadonlyArray<[string, unknown]> = [
      [OPERATIONS.attach.path, encoded(AttachRequest_JsonCodec.instance, attachRequest(room, key, "from-a-browser", Accept.Room, undefined))],
      [OPERATIONS.post.path, encoded(PostRequest_JsonCodec.instance, new PostRequest(room, alice.key, [], "from a browser", undefined, unique("request")))],
      [OPERATIONS.pull.path, encoded(PullRequest_JsonCodec.instance, new PullRequest(room, alice.key, 0, 1, 0, Activity.Idle))],
      [OPERATIONS.detach.path, encoded(DetachRequest_JsonCodec.instance, new DetachRequest(room, alice.key, undefined))],
    ];
    for (const [path, body] of forBrowser) assertFailure(await postJson(wire, path, browser, body), FAILURE_CODE.forbidden);
    const forToken: ReadonlyArray<[string, unknown]> = [
      [OPERATIONS.join.path, encoded(JoinRequest_JsonCodec.instance, new JoinRequest(room, "", undefined))],
      [OPERATIONS.leave.path, encoded(LeaveRequest_JsonCodec.instance, new LeaveRequest(room))],
      [OPERATIONS.say.path, encoded(SayRequest_JsonCodec.instance, new SayRequest(room, [], "from a token", undefined, unique("request")))],
      [OPERATIONS.readMark.path, encoded(MarkReadRequest_JsonCodec.instance, new MarkReadRequest(room, 0))],
      [OPERATIONS.archive.path, encoded(ArchiveRequest_JsonCodec.instance, new ArchiveRequest(room, true))],
    ];
    for (const [path, body] of forToken) assertFailure(await postJson(wire, path, bearer(wire), body), FAILURE_CODE.forbidden);
    assert.equal(await head(alice.client, room), alice.attached.room.lastSeq, "nothing was posted");
  });

  scenario("a body that is not the exact encoding of its request DTO is invalid and changes nothing", ["wire"], async (world, room) => {
    const wire = wireOf(world);
    const alice = await agent(world, "first", room, "worker");
    const history = { room, before: null, after: null, limit: 20, othersDirect: false };
    const { before: _before, ...withoutBefore } = history;
    const { othersDirect: _othersDirect, ...withoutOthersDirect } = history;
    const variants: ReadonlyArray<unknown> = [
      { ...history, extra: 1 },
      withoutOthersDirect,
      withoutBefore,
      { ...history, limit: "20" },
      { ...history, limit: 1.5 },
      { ...history, after: 4_294_967_297 },
      { ...history, othersDirect: "false" },
      [history],
    ];
    assert.equal((await postJson(wire, OPERATIONS.history.path, bearer(wire), history)).status, 200, "the exact encoding is served");
    for (const body of variants) assertFailure(await postJson(wire, OPERATIONS.history.path, bearer(wire), body), FAILURE_CODE.invalid);
    const pull = encoded(PullRequest_JsonCodec.instance, new PullRequest(room, alice.key, 0, 1, 0, Activity.Idle));
    assertFailure(await postJson(wire, OPERATIONS.pull.path, bearer(wire), { ...pull, activity: "idle" }), FAILURE_CODE.invalid);
    const posted = encoded(PostRequest_JsonCodec.instance, new PostRequest(room, alice.key, [], "the optional replyTo left out", undefined, unique("request")));
    const { replyTo: _replyTo, ...stringified } = posted;
    assertFailure(await postJson(wire, OPERATIONS.post.path, bearer(wire), stringified), FAILURE_CODE.invalid);
    assertFailure(await send(wire, "POST", OPERATIONS.post.path, { ...bearer(wire), "Content-Type": "application/json" }, "{"), FAILURE_CODE.invalid);
    assertFailure(await send(wire, "POST", OPERATIONS.post.path, { ...bearer(wire), "Content-Type": "text/plain" }, JSON.stringify(posted)), FAILURE_CODE.invalid);
    assertFailure(await postJson(wire, `${OPERATIONS.post.path}?room=${room}`, bearer(wire), posted), FAILURE_CODE.invalid);
    assert.equal(await head(alice.client, room), alice.attached.room.lastSeq, "no refused post was stored");
    assert.equal((await postJson(wire, OPERATIONS.post.path, bearer(wire), posted)).status, 200);
  });

  scenario("an unknown route, or a route with another method, is not-found", ["wire"], async (world) => {
    const wire = wireOf(world);
    assertFailure(await send(wire, "GET", "/api/v1/nothing", bearer(wire), undefined), FAILURE_CODE.notFound);
    assertFailure(await send(wire, "POST", OPERATIONS.whoami.path, { ...bearer(wire), "Content-Type": "application/json" }, "{}"), FAILURE_CODE.notFound);
  });
}
