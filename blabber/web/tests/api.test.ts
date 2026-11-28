/** The HTTP client against the bridge of the in-memory service: the exact request, the actor, refusals by code and reason. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { ACTOR_HEADER, Api, ApiFailure, FAILURE_CODE, FAILURE_REASON, NetworkFailure, VERSION_HEADER } from "../src/api.ts";
import { PROTOCOL_VERSION } from "../src/wire.ts";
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
