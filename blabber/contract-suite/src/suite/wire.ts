/**
 * The wire, for a world with raw HTTP access (`blabber/README.md`, "API"; design, sections 4.4, 4.5 and 7.1;
 * rulings R9, R10 and R16): routes without a credential, the version header, the credential and the actor header,
 * the kind of credential a route takes, and the exact encoding of a request. Requests are sent with `node:http`, so
 * that headers and bodies are exactly what the case writes.
 */
import assert from "node:assert/strict";
import { request as httpRequest, type IncomingHttpHeaders, type OutgoingHttpHeaders } from "node:http";
import { request as httpsRequest } from "node:https";
import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { FAILURE_CODE, FAILURE_STATUS, type FailureCode, PROTOCOL_VERSION } from "../client.ts";
import { ACTOR_HEADER, MAX_RESPONSE_BYTES, VERSION_HEADER } from "../http.ts";
import { OPERATIONS } from "../operations.ts";
import { agent, attachRequest, head, type Scenario, sessionKey, unique, type WireAccess, wireOf } from "./world.ts";

interface Answer {
  status: number;
  headers: IncomingHttpHeaders;
  body: Buffer;
}

function raw(wire: WireAccess, method: "GET" | "POST", path: string, headers: OutgoingHttpHeaders, body?: Uint8Array): Promise<Answer> {
  const url = new URL(path, wire.origin);
  const issue = url.protocol === "https:" ? httpsRequest : httpRequest;
  const length = body === undefined || headers["Transfer-Encoding"] !== undefined ? {} : { "Content-Length": body.byteLength };
  return new Promise((resolve, reject) => {
    const outgoing = issue(url, { method, headers: { ...headers, ...length }, agent: headers.Connection === "close" ? false : undefined }, (response) => {
      const chunks: Buffer[] = [];
      let size = 0;
      response.on("data", (chunk: Buffer) => {
        size += chunk.length;
        if (size > MAX_RESPONSE_BYTES) response.destroy(new Error("oversized HTTP reply"));
        else chunks.push(chunk);
      });
      response.on("end", () => resolve({ status: response.statusCode ?? 0, headers: response.headers, body: Buffer.concat(chunks) }));
      response.on("error", reject);
    });
    outgoing.on("error", (error) => {
      const transfer = headers["Transfer-Encoding"] ?? "fixed";
      reject(new Error(`${method} ${url.pathname} (${transfer}, ${body?.byteLength ?? 0} bytes, reused socket: ${outgoing.reusedSocket})`, { cause: error }));
    });
    outgoing.end(body);
  });
}

async function send(wire: WireAccess, method: "GET" | "POST", path: string, headers: OutgoingHttpHeaders, body?: Uint8Array): Promise<Answer> {
  const content = body === undefined ? {} : { "Content-Type": UEBA_MEDIA_TYPE };
  const answer = await raw(wire, method, path, { Accept: UEBA_MEDIA_TYPE, ...content, ...headers }, body);
  assert.equal(answer.headers["content-type"], UEBA_MEDIA_TYPE, `${method} ${path} (${answer.status})`);
  assert.equal(answer.headers["cache-control"], "no-store");
  return answer;
}

function bearer(wire: WireAccess): OutgoingHttpHeaders {
  return { Authorization: `Bearer ${wire.token("first")}`, [VERSION_HEADER]: PROTOCOL_VERSION };
}

/** A refusal without a reason: the optional tag is present and encodes absence (ruling R27). */
function assertFailure(answer: Answer, code: FailureCode): void {
  assert.equal(answer.status, FAILURE_STATUS[code]);
  const failure = decodeUeba(Failure.binCodec(), answer.body);
  assert.equal(failure.code, code);
  assert.equal(typeof failure.message, "string");
  assert.equal(failure.reason, undefined);
}

function assertUnnegotiated(answer: Answer, status: 406 | 415): void {
  assert.equal(answer.status, status);
  assert.equal(answer.headers["cache-control"], "no-store");
  assert.equal(answer.body.byteLength, 0);
}

export function wireCases(scenario: Scenario): void {
  scenario("health and versions answer without a credential, and ignore Host, Origin and the version header (R52); any other route of another host is forbidden", ["wire"], async (world) => {
    const wire = wireOf(world);
    const health = await send(wire, "GET", OPERATIONS.health.path, {});
    assert.deepEqual([health.status, decodeUeba(OPERATIONS.health.result, health.body).ok], [200, true]);
    const versions = await send(wire, "GET", OPERATIONS.versions.path, {});
    assert.deepEqual([versions.status, decodeUeba(OPERATIONS.versions.result, versions.body).toJSON()], [200, { current: PROTOCOL_VERSION, minimum: PROTOCOL_VERSION, supported: [PROTOCOL_VERSION] }]);
    const elsewhere = { Host: "elsewhere.test", Origin: "https://elsewhere.test", [VERSION_HEADER]: "0.1.0" };
    for (const path of [OPERATIONS.health.path, OPERATIONS.versions.path]) assert.equal((await send(wire, "GET", path, elsewhere)).status, 200, path);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...bearer(wire), Host: "elsewhere.test" }), FAILURE_CODE.forbidden);
  });

  scenario("legacy, ambiguous or missing media declarations are refused before a write, including on credential-free reads", ["wire"], async (world, room) => {
    const wire = wireOf(world);
    const alice = await agent(world, "first", room, "worker");
    const posted = encodeUeba(PostRequest.binCodec(), new PostRequest(room, alice.key, [], "only after negotiation", undefined, unique("request")));
    const path = OPERATIONS.post.path;
    for (const accept of [{}, { Accept: "application/json" }, { Accept: "*/*" }, { Accept: [UEBA_MEDIA_TYPE, UEBA_MEDIA_TYPE] }, { Accept: `${UEBA_MEDIA_TYPE};q=1` }]) {
      for (const read of [OPERATIONS.health.path, OPERATIONS.versions.path]) assertUnnegotiated(await raw(wire, "GET", read, accept), 406);
      assertUnnegotiated(await raw(wire, "POST", path, { ...bearer(wire), ...accept, "Content-Type": UEBA_MEDIA_TYPE }, posted), 406);
    }
    for (const type of [{}, { "Content-Type": "application/json" }, { "Content-Type": "text/plain" },
      { "Content-Type": [UEBA_MEDIA_TYPE, UEBA_MEDIA_TYPE] }, { "Content-Type": `${UEBA_MEDIA_TYPE};charset=utf-8` }]) {
      assertUnnegotiated(await raw(wire, "POST", path, { ...bearer(wire), Accept: UEBA_MEDIA_TYPE, ...type }, posted), 415);
    }
    assert.equal(await head(alice.client, room), alice.attached.room.lastSeq, "no unnegotiated post was stored");
    const success = await send(wire, "POST", path, bearer(wire), posted);
    assert.equal(success.status, 200);
    assert.equal(decodeUeba(OPERATIONS.post.result, success.body).replayed, false);
  });

  scenario("a version the server does not list, or two version headers, is version-mismatch; a request without the header is served", ["wire"], async (world) => {
    const wire = wireOf(world);
    const token = { Authorization: `Bearer ${wire.token("first")}` };
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...token, [VERSION_HEADER]: "0.1.0" }), FAILURE_CODE.versionMismatch);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...token, [VERSION_HEADER]: [PROTOCOL_VERSION, PROTOCOL_VERSION] }), FAILURE_CODE.versionMismatch);
    assert.equal((await send(wire, "GET", OPERATIONS.whoami.path, token)).status, 200);
  });

  scenario("a missing or unknown credential is unauthorized; two credentials (a bearer token beside a session cookie, two Authorization headers) are unauthorized, whether or not one is valid (R50)", ["wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const version = { [VERSION_HEADER]: PROTOCOL_VERSION };
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, version), FAILURE_CODE.unauthorized);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Authorization: `Bearer ${"A".repeat(43)}` }), FAILURE_CODE.unauthorized);
    const session = await wire.session("first");
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Cookie: `${session.cookie}x` }), FAILURE_CODE.unauthorized);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Cookie: session.cookie, Authorization: `Bearer ${wire.token("first")}` }), FAILURE_CODE.unauthorized);
    assertFailure(await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Authorization: [`Bearer ${wire.token("first")}`, `Bearer ${wire.token("second")}`] }),
      FAILURE_CODE.unauthorized);
    // R49: the scheme in any case is the bearer scheme.
    for (const scheme of ["bearer", "BEARER"]) assert.equal((await send(wire, "GET", OPERATIONS.whoami.path, { ...version, Authorization: `${scheme} ${wire.token("first")}` })).status, 200, scheme);
  });

  scenario("a browser request without the actor, or with a malformed one, is invalid; whoami needs none", ["wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const session = await wire.session("first");
    const browser = { Cookie: session.cookie, Origin: wire.origin, [VERSION_HEADER]: PROTOCOL_VERSION };
    assertFailure(await send(wire, "GET", OPERATIONS.rooms.path, browser), FAILURE_CODE.invalid);
    assertFailure(await send(wire, "GET", OPERATIONS.rooms.path, { ...browser, [ACTOR_HEADER]: "not-an-actor" }), FAILURE_CODE.invalid);
    assert.equal((await send(wire, "GET", OPERATIONS.rooms.path, { ...browser, [ACTOR_HEADER]: session.actor })).status, 200);
    assert.equal((await send(wire, "GET", OPERATIONS.whoami.path, browser)).status, 200);
  });

  scenario("a route used with the other kind of credential is forbidden", ["wire", "browsers"], async (world, room) => {
    const wire = wireOf(world);
    const alice = await agent(world, "first", room, "worker");
    const session = await wire.session("first");
    const browser = { Cookie: session.cookie, Origin: wire.origin, [ACTOR_HEADER]: session.actor, [VERSION_HEADER]: PROTOCOL_VERSION };
    const key = sessionKey();
    const forBrowser: ReadonlyArray<[string, Uint8Array]> = [
      [OPERATIONS.attach.path, encodeUeba(AttachRequest.binCodec(), attachRequest(room, key, "from-a-browser", Accept.Room, undefined))],
      [OPERATIONS.post.path, encodeUeba(PostRequest.binCodec(), new PostRequest(room, alice.key, [], "from a browser", undefined, unique("request")))],
      [OPERATIONS.pull.path, encodeUeba(PullRequest.binCodec(), new PullRequest(room, alice.key, 0, 1, 0, Activity.Idle))],
      [OPERATIONS.detach.path, encodeUeba(DetachRequest.binCodec(), new DetachRequest(room, alice.key, undefined))],
    ];
    for (const [path, body] of forBrowser) assertFailure(await send(wire, "POST", path, browser, body), FAILURE_CODE.forbidden);
    const forToken: ReadonlyArray<[string, Uint8Array]> = [
      [OPERATIONS.join.path, encodeUeba(JoinRequest.binCodec(), new JoinRequest(room, "", undefined))],
      [OPERATIONS.leave.path, encodeUeba(LeaveRequest.binCodec(), new LeaveRequest(room))],
      [OPERATIONS.say.path, encodeUeba(SayRequest.binCodec(), new SayRequest(room, [], "from a token", undefined, unique("request")))],
      [OPERATIONS.readMark.path, encodeUeba(MarkReadRequest.binCodec(), new MarkReadRequest(room, 0))],
      [OPERATIONS.archive.path, encodeUeba(ArchiveRequest.binCodec(), new ArchiveRequest(room, true))],
    ];
    for (const [path, body] of forToken) assertFailure(await send(wire, "POST", path, bearer(wire), body), FAILURE_CODE.forbidden);
    assert.equal(await head(alice.client, room), alice.attached.room.lastSeq, "nothing was posted");
  });

  scenario("a body that is not the exact encoding of its request DTO is invalid and changes nothing", ["wire"], async (world, room) => {
    const wire = wireOf(world);
    const alice = await agent(world, "first", room, "worker");
    const history = encodeUeba(HistoryRequest.binCodec(), new HistoryRequest(room, undefined, undefined, 20, false));
    // After the room: two absent options, the i32 limit and the othersDirect flag.
    const prefix = history.slice(0, -7);
    const variants = [
      Buffer.from([...history, 1]), history.slice(0, -1), Buffer.from([...prefix, ...history.slice(-6)]),
      Buffer.from([...prefix, 0, 0, 2, 0x32, 0x30, 0]), // a string where the limit belongs
      Buffer.from([...prefix, 0, 0, 0, 0, 0, 0, 0, 0, 0xf8, 0x3f, 0]), // f64 rather than i32
      Buffer.from([...prefix, 0, 1, 1, 0, 0, 0, 1, 0, 0, 0, ...history.slice(-5)]), // an i64 after
      Buffer.from([...history.slice(0, -1), 2]), Buffer.from([...prefix, 2, ...history.slice(-6)]),
      Buffer.from([1, ...history.slice(1)]), Buffer.concat([history, history]), Buffer.alloc(0),
    ];
    assert.equal((await send(wire, "POST", OPERATIONS.history.path, bearer(wire), history)).status, 200, "the exact encoding is served");
    for (const body of variants) assertFailure(await send(wire, "POST", OPERATIONS.history.path, bearer(wire), body), FAILURE_CODE.invalid);
    const pull = encodeUeba(PullRequest.binCodec(), new PullRequest(room, alice.key, 0, 1, 0, Activity.Idle));
    pull[pull.length - 1] = 0xff; // unknown Activity tag
    assertFailure(await send(wire, "POST", OPERATIONS.pull.path, bearer(wire), pull), FAILURE_CODE.invalid);

    const post = new PostRequest(room, alice.key, [], "the optional replyTo left out", undefined, unique("request"));
    const posted = Buffer.from(encodeUeba(PostRequest.binCodec(), post));
    // Both strings are short (one length byte). Drop the replyTo tag, corrupt the UTF-8 of a valid body, or
    // replace the empty recipient count with a negative or impossible one. A permissive reader could store this.
    const replyTo = posted.lastIndexOf(post.requestId) - 2;
    const start = posted.indexOf(post.body);
    const badText = Buffer.from(posted);
    badText[start] = 0xff;
    const count = (size: number) => {
      const bytes = Buffer.from(posted);
      bytes.writeInt32LE(size, start - 1 - 4);
      return bytes;
    };
    for (const body of [Buffer.concat([posted.subarray(0, replyTo), posted.subarray(replyTo + 1)]), posted.subarray(0, 1),
      Buffer.from([...posted, 0]), badText, count(-1), count(0x7fffffff)]) {
      assertFailure(await send(wire, "POST", OPERATIONS.post.path, bearer(wire), body), FAILURE_CODE.invalid);
    }
    assertFailure(await send(wire, "POST", `${OPERATIONS.post.path}?room=${room}`, bearer(wire), posted), FAILURE_CODE.invalid);
    assert.equal(await head(alice.client, room), alice.attached.room.lastSeq, "no refused post was stored");
    assert.equal((await send(wire, "POST", OPERATIONS.post.path, bearer(wire), posted)).status, 200);
  });

  scenario("the search and ordinary request bounds apply both to declared and streamed lengths", ["wire", "search"], async (world) => {
    const wire = wireOf(world);
    // Between the search cap and either fixture's ordinary cap. The same bytes get as far as the history decoder.
    const medium = Buffer.alloc(24 * 1024);
    const large = Buffer.alloc(64 * 1024);
    // A server can close after refusing a body it did not finish consuming. Each probe must observe its own
    // response, not race the previous connection's close in Node's keep-alive pool.
    const single = { ...bearer(wire), Connection: "close" };
    for (const headers of [single, { ...single, "Transfer-Encoding": "chunked" }]) {
      assertFailure(await send(wire, "POST", OPERATIONS.search.path, headers, medium), FAILURE_CODE.tooLarge);
      assertFailure(await send(wire, "POST", OPERATIONS.history.path, headers, medium), FAILURE_CODE.invalid);
      assertFailure(await send(wire, "POST", OPERATIONS.history.path, headers, large), FAILURE_CODE.tooLarge);
    }
  });

  scenario("an unknown route, or a route with another method, is not-found", ["wire"], async (world) => {
    const wire = wireOf(world);
    assertFailure(await send(wire, "GET", "/api/v1/nothing", bearer(wire)), FAILURE_CODE.notFound);
    assertFailure(await send(wire, "POST", OPERATIONS.whoami.path, bearer(wire)), FAILURE_CODE.notFound);
  });
}
